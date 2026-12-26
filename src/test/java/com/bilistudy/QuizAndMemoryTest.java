package com.bilistudy;

import com.bilistudy.agent.QuizAndMemoryService;
import com.bilistudy.config.LlmProperties;
import com.bilistudy.config.StudyProperties;
import com.bilistudy.ingest.TerminologyPolisher;
import com.bilistudy.model.WeaknessRecord;
import com.bilistudy.runtime.FakeLlmClient;
import com.bilistudy.runtime.LlmClient;
import com.bilistudy.service.StudyIndexService;
import com.bilistudy.storage.SqliteStudyRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class QuizAndMemoryTest {

    private static final String SAMPLE_SRT = """
            1
            00:01:20,000 --> 00:01:55,000
            SDD 规范驱动编程要求先编写清晰的规范文档与验收标准，再由 AI 编码实现，避免 Vibe Coding 失控。
            """;

    @Test
    void testQuizGenerateGradeWeaknessAccumulationAndResolve(@TempDir Path tempDir) {
        Path dbPath = tempDir.resolve("quiz.db");
        StudyProperties studyProps = new StudyProperties(dbPath.toString(), 45.0, 300.0, "");
        LlmProperties llmProps = new LlmProperties("https://api.deepseek.com/v1", "sk-fake", "deepseek-chat", 15, 0, 8000);

        try (SqliteStudyRepository repo = new SqliteStudyRepository(dbPath)) {
            StudyIndexService idx = new StudyIndexService(repo, studyProps);
            idx.ingestSrtText(
                    "BV1QUIZ", "SDD 实战", 1, "P1 规范驱动", "bili_ai",
                    SAMPLE_SRT, new TerminologyPolisher(Map.of()), true
            );

            FakeLlmClient fakeLlm = new FakeLlmClient();
            QuizAndMemoryService quizService = new QuizAndMemoryService(repo, fakeLlm, llmProps, new ObjectMapper());

            // 1. 生成自测题（模型即便返回越界 E99，也会被确定性回退绑定到真实 E1 跳转链接）
            fakeLlm.enqueueText("""
                    {
                      "questions": [
                        {
                          "question": "SDD 相比 Vibe Coding 的核心前置步骤是什么？",
                          "expected_points": "先写规范文档与验收标准，再生成代码",
                          "evidence_id": "E99"
                        }
                      ]
                    }
                    """);
            QuizAndMemoryService.QuizGenerationResult quiz = quizService.generateQuiz("BV1QUIZ", "SDD 规范驱动编程", 1);
            assertThat(quiz.degraded()).isFalse();
            assertThat(quiz.questions()).hasSize(1);
            QuizAndMemoryService.QuizQuestion q = quiz.questions().get(0);
            assertThat(q.evidenceId()).isEqualTo("E1");
            assertThat(q.jumpUrl()).isEqualTo("https://www.bilibili.com/video/BV1QUIZ?p=1&t=80");

            // 2. 第一次答错 -> 自动记入 weakness_memory（wrong_count = 1）
            fakeLlm.enqueueText("{\"passed\":false,\"score\":30,\"feedback\":\"未提到先写规范文档与验收标准\"}");
            QuizAndMemoryService.GradeResult g1 = quizService.gradeAndRecord(
                    "BV1QUIZ", q.topic(), q.question(), q.expectedPoints(), "直接让AI写代码", q.evidenceChunkId(), q.jumpUrl()
            );
            assertThat(g1.passed()).isFalse();
            assertThat(g1.recordedWeakness()).isNotNull();
            assertThat(g1.recordedWeakness().wrongCount()).isEqualTo(1);
            assertThat(g1.recordedWeakness().jumpUrl()).isEqualTo(q.jumpUrl());

            // 3. 同一题再次答错 -> 累加 wrong_count = 2（不产生重复垃圾行）
            fakeLlm.enqueueText("{\"passed\":false,\"score\":40,\"feedback\":\"仍缺少验收标准\"}");
            QuizAndMemoryService.GradeResult g2 = quizService.gradeAndRecord(
                    "BV1QUIZ", q.topic(), q.question(), q.expectedPoints(), "先写点注释", q.evidenceChunkId(), q.jumpUrl()
            );
            assertThat(g2.recordedWeakness().wrongCount()).isEqualTo(2);
            assertThat(quizService.listWeaknesses("BV1QUIZ", "active")).hasSize(1);

            // 4. 标记掌握 -> active 清零，resolved 有 1 条
            assertThat(quizService.markResolved(g2.recordedWeakness().id())).isTrue();
            assertThat(quizService.listWeaknesses("BV1QUIZ", "active")).isEmpty();
            List<WeaknessRecord> resolved = quizService.listWeaknesses("BV1QUIZ", "resolved");
            assertThat(resolved).hasSize(1);
            assertThat(resolved.get(0).status()).isEqualTo(WeaknessRecord.STATUS_RESOLVED);

            // 5. LLM 故障 -> 确定性降级出题
            fakeLlm.enqueueFailure(LlmClient.ErrorCode.TIMEOUT, "timeout");
            QuizAndMemoryService.QuizGenerationResult degradedQuiz = quizService.generateQuiz("BV1QUIZ", "SDD", 1);
            assertThat(degradedQuiz.degraded()).isTrue();
            assertThat(degradedQuiz.questions()).hasSize(1);
        }
    }
}
