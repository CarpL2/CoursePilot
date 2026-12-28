package com.bilistudy.agent;

import com.bilistudy.config.LlmProperties;
import com.bilistudy.model.SearchHit;
import com.bilistudy.model.WeaknessRecord;
import com.bilistudy.retrieval.HybridRetrievalService;
import com.bilistudy.runtime.EvidenceBundle;
import com.bilistudy.runtime.EvidenceItem;
import com.bilistudy.runtime.LlmClient;
import com.bilistudy.storage.StudyRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 防假懂学习闭环服务：基于真实课程证据出题 → 批改用户作答 → 答错沉淀到 weakness_memory（绑定精确视频秒数）→ 薄弱点回跳清单。
 */
@Service
public class QuizAndMemoryService {

    private static final String QUIZ_GEN_PROMPT = """
            你是大学期末/技术面试复习出题助手。请严格依据提供的课程证据 [E1]..[En]，生成指定数量的简答自测题，仅输出 JSON：
            {
              "questions": [
                {
                  "question": "考察核心理解的简答题题干",
                  "expected_points": "2-3条得分要点",
                  "evidence_id": "E1"
                }
              ]
            }
            规则：每道题必须有课程证据支撑，evidence_id 必须是提供的真实编号。
            """;

    private static final String GRADE_PROMPT = """
            你是严谨的期末复习批改助手。对比标准要点与学生作答，仅输出 JSON：
            {
              "passed": true 或 false,
              "score": 0 到 100 的整数,
              "feedback": "指出答对的部分与遗漏/错误之处（不超过80字）"
            }
            """;

    private final StudyRepository repository;
    private final LlmClient llmClient;
    private final LlmProperties llmProperties;
    private final ObjectMapper objectMapper;
    private final HybridRetrievalService hybridRetrievalService;

    @Autowired
    public QuizAndMemoryService(
            StudyRepository repository,
            LlmClient llmClient,
            LlmProperties llmProperties,
            ObjectMapper objectMapper,
            HybridRetrievalService hybridRetrievalService
    ) {
        this.repository = repository;
        this.llmClient = llmClient;
        this.llmProperties = llmProperties;
        this.objectMapper = objectMapper;
        this.hybridRetrievalService = hybridRetrievalService;
    }

    public QuizAndMemoryService(
            StudyRepository repository,
            LlmClient llmClient,
            LlmProperties llmProperties,
            ObjectMapper objectMapper
    ) {
        this(repository, llmClient, llmProperties, objectMapper, null);
    }

    public record QuizQuestion(
            String topic,
            String question,
            String expectedPoints,
            String evidenceId,
            Long evidenceChunkId,
            String timeRange,
            String jumpUrl
    ) {
    }

    public record QuizGenerationResult(
            String bvid,
            String topic,
            boolean degraded,
            List<QuizQuestion> questions
    ) {
    }

    public record GradeResult(
            boolean passed,
            int score,
            String feedback,
            boolean degraded,
            WeaknessRecord recordedWeakness
    ) {
    }

    public QuizGenerationResult generateQuiz(String bvid, String topic, int count) {
        int qCount = Math.max(1, Math.min(5, count));
        List<SearchHit> hits = hybridRetrievalService != null
                ? hybridRetrievalService.search(topic, 4, bvid).hits()
                : repository.searchBm25(topic, 4, bvid);
        if (hits.isEmpty()) {
            return new QuizGenerationResult(bvid, topic, false, List.of());
        }

        EvidenceBundle bundle = ContextAssembler.assemble(hits, Math.min(5000, llmProperties.maxContextChars()));
        Map<String, EvidenceItem> byId = bundle.byId();

        try {
            String prompt = "请围绕考点「" + topic + "」生成 " + qCount + " 道自测题。\n\n课程证据：\n" + bundle.toPromptContext();
            LlmClient.Response resp = llmClient.chat(LlmClient.Request.json(
                    List.of(LlmClient.Message.system(QUIZ_GEN_PROMPT), LlmClient.Message.user(prompt)),
                    0.3,
                    600
            ));
            JsonNode root = objectMapper.readTree(SyllabusAlignmentService.extractJson(resp.content()));
            JsonNode arr = root.path("questions");
            List<QuizQuestion> questions = new ArrayList<>();
            if (arr.isArray()) {
                for (JsonNode q : arr) {
                    String qText = q.path("question").asText("").trim();
                    String points = q.path("expected_points").asText("").trim();
                    String evId = q.path("evidence_id").asText("E1").trim().toUpperCase();
                    if (qText.isEmpty()) {
                        continue;
                    }
                    // 确定性绑定真实证据（绝不放行编造的 evidence_id）
                    EvidenceItem ev = byId.getOrDefault(evId, bundle.items().get(0));
                    questions.add(new QuizQuestion(
                            topic, qText, points, ev.id(), ev.chunkId(), ev.formatRange(), ev.jumpUrl()
                    ));
                }
            }
            if (!questions.isEmpty()) {
                return new QuizGenerationResult(bvid, topic, false, questions);
            }
        } catch (Exception ignored) {
            // 降级为确定性自测题
        }

        // 确定性降级：基于 Top-1 证据直接生成自测回忆卡
        EvidenceItem top = bundle.items().get(0);
        QuizQuestion fallback = new QuizQuestion(
                topic,
                "请结合课程内容，简述「" + topic + "」的核心要点与应用场景。",
                top.childText(),
                top.id(),
                top.chunkId(),
                top.formatRange(),
                top.jumpUrl()
        );
        return new QuizGenerationResult(bvid, topic, true, List.of(fallback));
    }

    public GradeResult gradeAndRecord(
            String bvid,
            String topic,
            String question,
            String expectedPoints,
            String userAnswer,
            Long evidenceChunkId,
            String jumpUrl
    ) {
        long courseId = repository.findCourseIdByBvid(bvid)
                .orElseGet(() -> repository.upsertCourse(bvid, bvid, 0.0));

        boolean passed;
        int score;
        String feedback;
        boolean degraded = false;

        try {
            String prompt = "题目：" + question + "\n标准要点：" + expectedPoints + "\n学生作答：" + userAnswer;
            LlmClient.Response resp = llmClient.chat(LlmClient.Request.json(
                    List.of(LlmClient.Message.system(GRADE_PROMPT), LlmClient.Message.user(prompt)),
                    0.1,
                    250
            ));
            JsonNode node = objectMapper.readTree(SyllabusAlignmentService.extractJson(resp.content()));
            passed = node.path("passed").asBoolean(false);
            score = Math.max(0, Math.min(100, node.path("score").asInt(passed ? 85 : 40)));
            feedback = node.path("feedback").asText(passed ? "回答准确，已掌握核心要点。" : "未完整覆盖核心要点，建议回看对应片段。");
        } catch (Exception e) {
            degraded = true;
            String ans = userAnswer == null ? "" : userAnswer.trim();
            passed = ans.length() >= 15;
            score = passed ? 75 : 30;
            feedback = passed
                    ? "（降级批改）作答较完整，请自行对照标准要点核验。"
                    : "（降级批改）作答过于简略，已记录至薄弱点错题本，建议点击跳转回看原视频。";
        }

        WeaknessRecord recorded = null;
        if (!passed) {
            recorded = repository.recordWeakness(
                    courseId, topic, question, userAnswer, expectedPoints, evidenceChunkId, jumpUrl
            );
        }
        return new GradeResult(passed, score, feedback, degraded, recorded);
    }

    public List<WeaknessRecord> listWeaknesses(String bvid, String status) {
        return repository.findCourseIdByBvid(bvid)
                .map(cid -> repository.listWeaknesses(cid, status))
                .orElse(List.of());
    }

    public boolean markResolved(long weaknessId) {
        return repository.updateWeaknessStatus(weaknessId, WeaknessRecord.STATUS_RESOLVED);
    }
}
