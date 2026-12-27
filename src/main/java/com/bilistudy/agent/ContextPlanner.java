package com.bilistudy.agent;

import com.bilistudy.config.LlmProperties;
import com.bilistudy.runtime.LlmClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 语义意图路由与 PlanValidator 确定性校验器：
 * - 确定性规则规划（零额外延迟，适合常规本地问答）
 * - 可选 LLM 语义规划（失败自动剥围栏重试 1 次，仍失败无缝降级回规则路由）
 * - PlanValidator：对 topK、字符预算、改写查询做硬边界裁剪并记录 corrections，消除脆弱 LLM 输出风险
 */
@Component
public class ContextPlanner {

    public static final int MIN_TOP_K = 1;
    public static final int MAX_TOP_K = 8;
    public static final int MIN_CONTEXT_CHARS = 1000;
    public static final int MAX_CONTEXT_CHARS = 20000;

    private static final String PLANNER_SYSTEM_PROMPT = """
            你是课程学习 Agent 的上下文规划器。根据用户问题输出严格 JSON（不要输出解释文本）：
            {
              "intent": "CONCEPT_LOCATE" | "CROSS_PART_COMPARE" | "SYLLABUS_CHECK" | "WEAKNESS_REVIEW",
              "top_k": 3~8 的整数,
              "max_context_chars": 4000~14000 的整数,
              "include_syllabus": true | false,
              "include_weaknesses": true | false,
              "rewritten_query": "适合课程字幕检索的精炼关键词"
            }
            """;

    private final LlmClient llmClient;
    private final LlmProperties llmProperties;
    private final ObjectMapper objectMapper;

    @Autowired
    public ContextPlanner(LlmClient llmClient, LlmProperties llmProperties, ObjectMapper objectMapper) {
        this.llmClient = llmClient;
        this.llmProperties = llmProperties;
        this.objectMapper = objectMapper;
    }

    public ContextPlan planDeterministic(String query, int requestedTopK) {
        return planDeterministic(query, requestedTopK, llmProperties.maxContextChars());
    }

    public ContextPlan planDeterministic(String query, int requestedTopK, int defaultMaxChars) {
        String q = query == null ? "" : query.trim();
        String lower = q.toLowerCase(Locale.ROOT);

        ContextPlan.Intent intent = ContextPlan.Intent.CONCEPT_LOCATE;
        int targetTopK = requestedTopK > 0 ? requestedTopK : 5;
        int targetChars = defaultMaxChars > 0 ? defaultMaxChars : 12000;
        boolean includeSyllabus = false;
        boolean includeWeaknesses = false;

        if (containsAny(lower, "区别", "对比", "异同", "比较", "联系", "综合", "总结", "跨分p", "跨章节", "vs")) {
            intent = ContextPlan.Intent.CROSS_PART_COMPARE;
            targetTopK = Math.max(targetTopK, 6);
            includeSyllabus = true;
        } else if (containsAny(lower, "考纲", "重点", "必考", "考不考", "考点", "期末", "考试范围", "划重点")) {
            intent = ContextPlan.Intent.SYLLABUS_CHECK;
            targetTopK = Math.max(targetTopK, 5);
            includeSyllabus = true;
            includeWeaknesses = true;
        } else if (containsAny(lower, "错题", "薄弱", "易错", "不会", "巩固", "盲区", "常错")) {
            intent = ContextPlan.Intent.WEAKNESS_REVIEW;
            targetTopK = Math.max(targetTopK, 4);
            includeWeaknesses = true;
        }

        String rewritten = rewriteForSubtitleSearch(q, intent);
        ContextPlan raw = new ContextPlan(
                intent,
                targetTopK,
                targetChars,
                includeSyllabus,
                includeWeaknesses,
                rewritten,
                false,
                List.of()
        );
        return validateAndClamp(raw, q, defaultMaxChars);
    }

    /**
     * 剥离学习元意图词（如“期末考纲重点是什么”），避免污染字幕 BM25 词法覆盖率门控。
     */
    static String rewriteForSubtitleSearch(String query, ContextPlan.Intent intent) {
        if (query == null || query.isBlank()) {
            return "";
        }
        if (intent == ContextPlan.Intent.CONCEPT_LOCATE) {
            return query.trim();
        }
        String cleaned = query
                .replaceAll("(期末考纲|考纲重点|考试范围|高频错题|历史错题|薄弱点|划重点|考不考|考纲|考点|期末|重点|错题|薄弱|易错|帮我|请问|巩固一下|巩固|总结一下|对比一下|是什么|有哪些|怎么|如何)", " ")
                .replaceAll("[？?！!，,。、的]+", " ")
                .replaceAll("\\s+", " ")
                .trim();
        return cleaned.length() >= 2 ? cleaned : query.trim();
    }

    /**
     * LLM 语义规划（带 JSON 剥围栏重试 1 次 + PlanValidator 校验 + 异常降级规则路由）。
     */
    public ContextPlan planWithLlm(String query, int requestedTopK, int defaultMaxChars) {
        String q = query == null ? "" : query.trim();
        LlmClient.Request req = LlmClient.Request.json(
                List.of(
                        LlmClient.Message.system(PLANNER_SYSTEM_PROMPT),
                        LlmClient.Message.user("用户问题：" + q + "\n默认 top_k=" + (requestedTopK > 0 ? requestedTopK : 5))
                ),
                0.0,
                300
        );

        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                LlmClient.Response resp = llmClient.chat(req);
                ContextPlan parsed = parsePlanJson(resp.content(), q, requestedTopK, defaultMaxChars);
                if (parsed != null) {
                    return validateAndClamp(parsed, q, defaultMaxChars);
                }
            } catch (LlmClient.LlmException e) {
                break;
            }
        }

        ContextPlan fallback = planDeterministic(q, requestedTopK, defaultMaxChars);
        List<String> corrections = new ArrayList<>(fallback.corrections());
        corrections.add("llm_plan_fallback_to_rules");
        return new ContextPlan(
                fallback.intent(),
                fallback.topK(),
                fallback.maxContextChars(),
                fallback.includeSyllabus(),
                fallback.includeWeaknesses(),
                fallback.rewrittenQuery(),
                true,
                List.copyOf(corrections)
        );
    }

    /**
     * PlanValidator：确定性边界检查与修复。
     */
    public static ContextPlan validateAndClamp(ContextPlan raw, String originalQuery, int defaultMaxChars) {
        List<String> corrections = new ArrayList<>(raw.corrections() == null ? List.of() : raw.corrections());

        ContextPlan.Intent intent = raw.intent();
        if (intent == null) {
            intent = ContextPlan.Intent.CONCEPT_LOCATE;
            corrections.add("intent_defaulted_to_CONCEPT_LOCATE");
        }

        int topK = raw.topK();
        if (topK < MIN_TOP_K) {
            topK = MIN_TOP_K;
            corrections.add("topK_clamped_min:" + MIN_TOP_K);
        } else if (topK > MAX_TOP_K) {
            topK = MAX_TOP_K;
            corrections.add("topK_clamped_max:" + MAX_TOP_K);
        }

        int maxChars = raw.maxContextChars();
        if (maxChars <= 0) {
            maxChars = defaultMaxChars > 0 ? defaultMaxChars : 12000;
            corrections.add("maxContextChars_defaulted");
        }
        if (maxChars < MIN_CONTEXT_CHARS) {
            maxChars = MIN_CONTEXT_CHARS;
            corrections.add("maxContextChars_clamped_min:" + MIN_CONTEXT_CHARS);
        } else if (maxChars > MAX_CONTEXT_CHARS) {
            maxChars = MAX_CONTEXT_CHARS;
            corrections.add("maxContextChars_clamped_max:" + MAX_CONTEXT_CHARS);
        }

        String rewritten = raw.rewrittenQuery();
        if (rewritten == null || rewritten.isBlank()) {
            rewritten = originalQuery == null ? "" : originalQuery.trim();
            corrections.add("rewrittenQuery_repaired_to_original");
        }

        return new ContextPlan(
                intent,
                topK,
                maxChars,
                raw.includeSyllabus(),
                raw.includeWeaknesses(),
                rewritten,
                raw.fallbackUsed(),
                List.copyOf(corrections)
        );
    }

    private ContextPlan parsePlanJson(String rawContent, String originalQuery, int requestedTopK, int defaultMaxChars) {
        if (rawContent == null || rawContent.isBlank()) {
            return null;
        }
        String cleaned = stripJsonFences(rawContent);
        try {
            JsonNode root = objectMapper.readTree(cleaned);
            if (!root.isObject()) {
                return null;
            }
            ContextPlan.Intent intent = parseIntent(root.path("intent").asText(""));
            int topK = root.has("top_k") ? root.path("top_k").asInt(requestedTopK > 0 ? requestedTopK : 5)
                    : (requestedTopK > 0 ? requestedTopK : 5);
            int maxChars = root.has("max_context_chars")
                    ? root.path("max_context_chars").asInt(defaultMaxChars)
                    : defaultMaxChars;
            boolean includeSyllabus = root.path("include_syllabus").asBoolean(false);
            boolean includeWeaknesses = root.path("include_weaknesses").asBoolean(false);
            String rewritten = root.path("rewritten_query").asText(originalQuery);

            return new ContextPlan(
                    intent,
                    topK,
                    maxChars,
                    includeSyllabus,
                    includeWeaknesses,
                    rewritten,
                    false,
                    List.of()
            );
        } catch (Exception e) {
            return null;
        }
    }

    private static ContextPlan.Intent parseIntent(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return ContextPlan.Intent.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String stripJsonFences(String raw) {
        String s = raw.trim();
        if (s.startsWith("```")) {
            int firstNewline = s.indexOf('\n');
            if (firstNewline > 0) {
                s = s.substring(firstNewline + 1);
            }
            if (s.endsWith("```")) {
                s = s.substring(0, s.length() - 3);
            }
        }
        int start = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return s.substring(start, end + 1).trim();
        }
        return s.trim();
    }

    private static boolean containsAny(String text, String... keywords) {
        for (String kw : keywords) {
            if (text.contains(kw)) {
                return true;
            }
        }
        return false;
    }
}
