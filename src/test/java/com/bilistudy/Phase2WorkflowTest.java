package com.bilistudy;

import com.bilistudy.agent.GlossaryGeneratorService;
import com.bilistudy.agent.StudyQaService;
import com.bilistudy.agent.SyllabusAlignmentService;
import com.bilistudy.config.LlmProperties;
import com.bilistudy.config.StudyProperties;
import com.bilistudy.ingest.TerminologyPolisher;
import com.bilistudy.model.AlignmentRecord;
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

class Phase2WorkflowTest {

    private static final String SAMPLE_COURSE_SRT = """
            1
            00:00:00,000 --> 00:00:15,000
            大家好，今天介绍 SDD 规范驱动编程的核心理念。

            2
            00:00:25,000 --> 00:00:45,000
            很多同学每天都在使用 web coding，而 SDD 强调先写规范再生成代码。

            3
            00:05:10,000 --> 00:05:40,000
            最后我们看一下 Redis 的 RDB 快照和 AOF 追加日志持久化机制。
            """;

    private static LlmProperties testLlmProps() {
        return new LlmProperties("https://api.deepseek.com/v1", "sk-fake", "deepseek-chat", 15, 0, 8000);
    }

    @Test
    void testQaGroundedAnswerHallucinationInterceptionRefusalAndDegradedFallback(@TempDir Path tempDir) {
        Path dbPath = tempDir.resolve("qa.db");
        StudyProperties studyProps = new StudyProperties(dbPath.toString(), 45.0, 300.0, "");
        TerminologyPolisher polisher = new TerminologyPolisher(Map.of("Vibe Coding", List.of("web coding")));

        try (SqliteStudyRepository repo = new SqliteStudyRepository(dbPath)) {
            StudyIndexService indexService = new StudyIndexService(repo, studyProps);
            indexService.ingestSrtText(
                    "BV1QA", "SDD 实战课", 1, "P1 核心概念", "bili_ai",
                    SAMPLE_COURSE_SRT, polisher, true
            );

            FakeLlmClient fakeLlm = new FakeLlmClient();
            StudyQaService qaService = new StudyQaService(repo, fakeLlm, testLlmProps());

            // 1. 正常带合法引用回答
            fakeLlm.enqueueText("SDD 强调先写规范再生成代码，与凭感觉的 Vibe Coding 不同 [E1]。");
            StudyQaService.QaResponse okResp = qaService.answer("Vibe Coding 和 SDD 有什么区别", "BV1QA", 3);
            assertThat(okResp.refused()).isFalse();
            assertThat(okResp.degraded()).isFalse();
            assertThat(okResp.citationValid()).isTrue();
            assertThat(okResp.citations()).hasSize(1);
            assertThat(okResp.citations().get(0).jumpUrl()).startsWith("https://www.bilibili.com/video/BV1QA?p=1&t=");

            // 2. 模型编造越界引用 [E99] 与虚假时间戳 [p1 59:59] -> 被确定性拦截
            fakeLlm.enqueueText("根据 [E1] 可知核心区别，另见 [E99] 和 [p1 59:59]。");
            StudyQaService.QaResponse badResp = qaService.answer("Vibe Coding", "BV1QA", 3);
            assertThat(badResp.citationValid()).isFalse();
            assertThat(badResp.invalidCitations()).contains("[E99]", "[p1 59:59]");
            assertThat(badResp.answer()).doesNotContain("[E99]").doesNotContain("[p1 59:59]");

            // 3. 课程未讲到的超纲题 -> 确定性拒答，不浪费 LLM 调用
            int callsBefore = fakeLlm.getRecordedRequests().size();
            StudyQaService.QaResponse refusal = qaService.answer("量子纠缠的贝尔不等式推导", "BV1QA", 3);
            assertThat(refusal.refused()).isTrue();
            assertThat(refusal.citations()).isEmpty();
            assertThat(fakeLlm.getRecordedRequests().size()).isEqualTo(callsBefore);

            // 3b. BM25 沾边命中但模型判为证据不足 -> refused=true 时清空误导性跳转链接
            fakeLlm.enqueueText("当前课程证据不足，[E1] 未涉及该问题。");
            StudyQaService.QaResponse llmRefusal = qaService.answer("Vibe Coding", "BV1QA", 3);
            assertThat(llmRefusal.refused()).isTrue();
            assertThat(llmRefusal.citations()).isEmpty();

            // 4. LLM 故障 -> 自动降级为确定性检索定位（仍返回精确跳转链接）
            fakeLlm.enqueueFailure(LlmClient.ErrorCode.TIMEOUT, "timeout");
            StudyQaService.QaResponse degraded = qaService.answer("Redis 持久化", "BV1QA", 3);
            assertThat(degraded.degraded()).isTrue();
            assertThat(degraded.citationValid()).isTrue();
            assertThat(degraded.citations()).isNotEmpty();
            assertThat(degraded.citations().get(0).jumpUrl()).isEqualTo("https://www.bilibili.com/video/BV1QA?p=1&t=310");
        }
    }

    @Test
    void testSyllabusAlignmentAndAutoGlossaryGeneration(@TempDir Path tempDir) {
        Path dbPath = tempDir.resolve("align.db");
        StudyProperties studyProps = new StudyProperties(dbPath.toString(), 45.0, 300.0, "");
        ObjectMapper mapper = new ObjectMapper();

        try (SqliteStudyRepository repo = new SqliteStudyRepository(dbPath)) {
            FakeLlmClient fakeLlm = new FakeLlmClient();

            // 1. 测试自动生成术语表并缓存到 SQLite
            fakeLlm.enqueueText("{\"Vibe Coding\": [\"web coding\", \"外部coding\"]}");
            GlossaryGeneratorService glossaryService = new GlossaryGeneratorService(repo, fakeLlm, mapper);
            TerminologyPolisher generated = glossaryService.generateAndCache(
                    "BV1ALIGN", List.of("课程标题：从 Vibe Coding 到 SDD")
            );
            assertThat(generated.polish("每天都在用 web coding").polishedText()).contains("Vibe Coding");

            // 2. 用生成的术语表入库字幕（总时长 340s）
            StudyIndexService indexService = new StudyIndexService(repo, studyProps);
            indexService.ingestSrtText(
                    "BV1ALIGN", "SDD 实战课", 1, "P1 核心概念", "bili_ai",
                    SAMPLE_COURSE_SRT, generated, true
            );

            // 3. 导入考纲（1 个课内重点 + 1 个靠“日志”沾边命中的超纲点 + 1 个零命中超纲点）并执行考点对齐
            SyllabusAlignmentService alignService = new SyllabusAlignmentService(repo, fakeLlm, testLlmProps(), mapper);
            alignService.importTextSyllabus("BV1ALIGN", "SDD 实战课", "final.md", """
                    # 期末考纲
                    - Vibe Coding 与 SDD：掌握规范驱动编程核心区别
                    - Raft 一致性算法：领导者选举与日志复制
                    - 量子纠缠：贝尔不等式推导
                    """);

            fakeLlm.enqueueText("""
                    {"verdict":"must_watch","evidence_id":"E1","relevance":0.95,"reason":"直接对比了 Vibe Coding 与 SDD"}
                    """);
            fakeLlm.enqueueText("""
                    {"verdict":"not_covered","evidence_id":"","relevance":0.0,"reason":"片段讲的是 Redis AOF 日志，并非 Raft 一致性算法"}
                    """);

            SyllabusAlignmentService.AlignmentReport report = alignService.alignCourse("BV1ALIGN");
            assertThat(report.totalTopics()).isEqualTo(3);
            assertThat(report.mustWatchCount()).isEqualTo(1);
            assertThat(report.notCoveredCount()).isEqualTo(2);
            assertThat(report.degraded()).isFalse();
            assertThat(report.savedPercent()).isGreaterThan(0.0);
            assertThat(report.items().get(0).verdict()).isEqualTo(AlignmentRecord.VERDICT_MUST_WATCH);
            assertThat(report.items().get(0).matchedEvidence()).isNotNull();
            assertThat(report.items().get(1).verdict()).isEqualTo(AlignmentRecord.VERDICT_NOT_COVERED);
            assertThat(report.items().get(2).verdict()).isEqualTo(AlignmentRecord.VERDICT_NOT_COVERED);
        }
    }
}
