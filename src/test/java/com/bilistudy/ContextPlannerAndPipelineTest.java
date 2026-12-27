package com.bilistudy;

import com.bilistudy.agent.ContextAssembler;
import com.bilistudy.agent.ContextPlan;
import com.bilistudy.agent.ContextPlanner;
import com.bilistudy.agent.StudyQaService;
import com.bilistudy.config.LlmProperties;
import com.bilistudy.config.StudyProperties;
import com.bilistudy.ingest.TerminologyPolisher;
import com.bilistudy.model.SearchHit;
import com.bilistudy.model.SyllabusItem;
import com.bilistudy.model.WeaknessRecord;
import com.bilistudy.runtime.CitationValidator;
import com.bilistudy.runtime.EvidenceBundle;
import com.bilistudy.runtime.FakeLlmClient;
import com.bilistudy.service.StudyIndexService;
import com.bilistudy.storage.SqliteStudyRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ContextPlannerAndPipelineTest {

    private static LlmProperties testProps() {
        return new LlmProperties("deepseek", "https://api.deepseek.com/v1", "sk-test", "deepseek-chat", 15, 0, 8000);
    }

    @Test
    void testDeterministicIntentRoutingAndPlanValidatorClamping() {
        FakeLlmClient fakeLlm = new FakeLlmClient();
        ContextPlanner planner = new ContextPlanner(fakeLlm, testProps(), new ObjectMapper());

        ContextPlan compare = planner.planDeterministic("Vibe Coding 与 SDD 的核心区别是什么？", 3);
        assertThat(compare.intent()).isEqualTo(ContextPlan.Intent.CROSS_PART_COMPARE);
        assertThat(compare.topK()).isGreaterThanOrEqualTo(6);
        assertThat(compare.includeSyllabus()).isTrue();

        ContextPlan syllabus = planner.planDeterministic("期末考纲重点有哪些？", 3);
        assertThat(syllabus.intent()).isEqualTo(ContextPlan.Intent.SYLLABUS_CHECK);
        assertThat(syllabus.includeSyllabus()).isTrue();
        assertThat(syllabus.includeWeaknesses()).isTrue();

        ContextPlan weakness = planner.planDeterministic("帮我巩固一下高频错题", 3);
        assertThat(weakness.intent()).isEqualTo(ContextPlan.Intent.WEAKNESS_REVIEW);
        assertThat(weakness.includeWeaknesses()).isTrue();

        // PlanValidator 越界字段硬修正
        ContextPlan badRaw = new ContextPlan(null, 99, 50, false, false, "   ", false, List.of());
        ContextPlan validated = ContextPlanner.validateAndClamp(badRaw, "原始问题", 8000);
        assertThat(validated.intent()).isEqualTo(ContextPlan.Intent.CONCEPT_LOCATE);
        assertThat(validated.topK()).isEqualTo(ContextPlanner.MAX_TOP_K);
        assertThat(validated.maxContextChars()).isEqualTo(ContextPlanner.MIN_CONTEXT_CHARS);
        assertThat(validated.rewrittenQuery()).isEqualTo("原始问题");
        assertThat(validated.corrections()).hasSize(4);
    }

    @Test
    void testLlmSemanticPlanningStripFencesAndFallbackOnInvalidJson() {
        FakeLlmClient fakeLlm = new FakeLlmClient();
        ContextPlanner planner = new ContextPlanner(fakeLlm, testProps(), new ObjectMapper());

        // 1. 合法带 markdown 围栏 JSON 且字段越界 -> 自动剥围栏 + PlanValidator 修正
        fakeLlm.enqueueText("""
                ```json
                {"intent":"CROSS_PART_COMPARE","top_k":20,"max_context_chars":50000,"include_syllabus":true,"include_weaknesses":false,"rewritten_query":"Vibe Coding SDD 对比"}
                ```
                """);
        ContextPlan ok = planner.planWithLlm("对比 Vibe Coding 和 SDD", 3, 8000);
        assertThat(ok.fallbackUsed()).isFalse();
        assertThat(ok.intent()).isEqualTo(ContextPlan.Intent.CROSS_PART_COMPARE);
        assertThat(ok.topK()).isEqualTo(ContextPlanner.MAX_TOP_K);
        assertThat(ok.maxContextChars()).isEqualTo(ContextPlanner.MAX_CONTEXT_CHARS);
        assertThat(ok.rewrittenQuery()).isEqualTo("Vibe Coding SDD 对比");

        // 2. 连续两次返回非法非 JSON 文本 -> 自动降级确定性规则路由
        fakeLlm.enqueueText("抱歉我无法输出 JSON");
        fakeLlm.enqueueText("还是非 JSON");
        ContextPlan degraded = planner.planWithLlm("我的错题薄弱点是什么", 3, 8000);
        assertThat(degraded.fallbackUsed()).isTrue();
        assertThat(degraded.intent()).isEqualTo(ContextPlan.Intent.WEAKNESS_REVIEW);
        assertThat(degraded.corrections()).contains("llm_plan_fallback_to_rules");
    }

    @Test
    void testCenteredWindowExtractionAndMultiSourceIsolation() {
        String prefix = "A".repeat(200);
        String child = "CORE_TARGET_SEGMENT";
        String suffix = "Z".repeat(200);
        String parent = prefix + child + suffix;

        String window = ContextAssembler.extractCenteredWindow(parent, child, 80);
        assertThat(window).contains(child);
        assertThat(window).startsWith("...").endsWith("...");
        assertThat(window).contains("AAA").contains("ZZZ");

        // 多源组装不能污染 [E#] 引用体系
        SearchHit hit = new SearchHit(
                10L, "BV1TEST", "测试课", 1, "P1", 10, 40, 1.0,
                child, child, parent, "https://www.bilibili.com/video/BV1TEST?p=1&t=10", List.of("CORE")
        );
        EvidenceBundle bundle = ContextAssembler.assemble(List.of(hit), 6000);
        List<SyllabusItem> syllabus = List.of(new SyllabusItem(1L, 1L, "s.md", "p.1", "核心考点", "要求熟练掌握"));
        List<WeaknessRecord> weaknesses = List.of(new WeaknessRecord(1L, 1L, "核心考点", "什么是核心?", "忘写", "必须答出要点", "active", 2, 10L, "", ""));

        String prompt = ContextAssembler.toMultiSourcePromptContext(bundle, syllabus, weaknesses);
        assertThat(prompt).contains("[E1]").contains("课程考纲相关要求").contains("个人历史薄弱点提醒");

        // 验证如果模型只引用 [E1] 合法，如果错把考纲/错题编成 [E2] 会被 CitationValidator 拦截
        CitationValidator.ValidationResult bad = CitationValidator.validate("结论来自视频 [E1] 和考纲 [E2]。", bundle);
        assertThat(bad.valid()).isFalse();
        assertThat(bad.invalidCitations()).contains("[E2]");
    }

    @Test
    void testCrossCourseQaAndPipelineMetrics(@TempDir Path tempDir) {
        Path dbPath = tempDir.resolve("multi.db");
        StudyProperties studyProps = new StudyProperties(dbPath.toString(), 45.0, 300.0, "");
        try (SqliteStudyRepository repo = new SqliteStudyRepository(dbPath)) {
            StudyIndexService indexService = new StudyIndexService(repo, studyProps);
            indexService.ingestSrtText("BV1OS", "操作系统", 1, "P1 进程调度", "bili_ai", """
                    1
                    00:00:10,000 --> 00:00:35,000
                    操作系统中的死锁产生需要互斥、占有且等待、不可剥夺和循环等待四个必要条件。
                    """, TerminologyPolisher.empty(), true);
            indexService.ingestSrtText("BV1NET", "计算机网络", 1, "P1 TCP", "bili_ai", """
                    1
                    00:01:00,000 --> 00:01:30,000
                    TCP 三次握手用于同步双方的初始序列号并确认收发能力。
                    """, TerminologyPolisher.empty(), true);

            long osCourseId = repo.findCourseIdByBvid("BV1OS").orElseThrow();
            repo.replaceSyllabusItems(osCourseId, "os.md", List.of(
                    new SyllabusItem(0L, osCourseId, "os.md", "p.5", "死锁四个必要条件", "期末必考简答题")
            ));

            FakeLlmClient fakeLlm = new FakeLlmClient();
            StudyQaService qaService = new StudyQaService(repo, fakeLlm, testProps());

            // 1. 跨课程检索（bvid="ALL"）能同时跨两门课命中 TCP
            fakeLlm.enqueueText("TCP 三次握手用于同步初始序列号 [E1]。");
            StudyQaService.QaResponse allResp = qaService.answer("TCP 三次握手的作用是什么？", "ALL", 3);
            assertThat(allResp.refused()).isFalse();
            assertThat(allResp.citations()).hasSize(1);
            assertThat(allResp.citations().get(0).bvid()).isEqualTo("BV1NET");
            assertThat(allResp.pipeline().intent()).isEqualTo("CONCEPT_LOCATE");

            // 2. 考纲重点提问自动注入考纲区块并体现在 ContextPipelineMetrics 中
            fakeLlm.enqueueText("死锁有四个必要条件，属于期末必考内容 [E1]。");
            StudyQaService.QaResponse sylResp = qaService.answer("死锁的期末考纲重点是什么？", "BV1OS", 3);
            assertThat(sylResp.pipeline().intent()).isEqualTo("SYLLABUS_CHECK");
            assertThat(sylResp.pipeline().syllabusInjected()).isEqualTo(1);
            assertThat(fakeLlm.getRecordedRequests().get(1).messages().get(1).content()).contains("课程考纲相关要求");
        }
    }
}
