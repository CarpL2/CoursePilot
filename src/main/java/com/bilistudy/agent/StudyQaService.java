package com.bilistudy.agent;

import com.bilistudy.config.LlmProperties;
import com.bilistudy.model.SearchHit;
import com.bilistudy.model.SyllabusItem;
import com.bilistudy.model.WeaknessRecord;
import com.bilistudy.retrieval.HybridRetrievalService;
import com.bilistudy.runtime.CitationValidator;
import com.bilistudy.runtime.EvidenceBundle;
import com.bilistudy.runtime.EvidenceItem;
import com.bilistudy.runtime.LlmClient;
import com.bilistudy.storage.StudyRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;

/**
 * 以题定位到秒（单课 / 跨课程问答）Agent 工作流。
 * 全链路：ContextPlanner 意图路由 → PlanValidator 边界校验 → BM25/混合检索 → 对称窗口 Small-to-Big + 多源上下文组装 → 薄 LlmClient 生成 → CitationValidator 确定性校验 → Trace 落表。
 */
@Service
public class StudyQaService {

    private static final String REFUSAL_NO_EVIDENCE =
            "未在已索引的课程字幕中找到与该问题直接相关的讲解片段，为避免编造时间戳，暂时无法给出课程定位回答。";

    private static final String SYSTEM_PROMPT = """
            你是 CoursePilot 课程学习助手。请严格遵循以下规则回答用户问题：
            1. 只能依据下方【可引用课程视频证据】中的 [E1]..[En] 作答，严禁引入课程中未提及的时间点或编造出处。
            2. 每个核心结论后必须标注对应的证据编号，例如 [E1] 或 [E2]。
            3. 【课程考纲相关要求】与【个人历史薄弱点提醒】仅作为组织讲解重点的只读背景，绝不可编造为 [E#] 视频引用。
            4. 如果提供的视频证据不足以回答该问题，请明确说明“当前课程证据不足”，不要猜测或硬凑。
            5. 回答要简洁、结构化，突出考点与做题要点。
            """;

    private final StudyRepository repository;
    private final LlmClient llmClient;
    private final LlmProperties llmProperties;
    private final ContextPlanner contextPlanner;
    private final ObjectMapper objectMapper;
    private final HybridRetrievalService hybridRetrievalService;

    @Autowired
    public StudyQaService(
            StudyRepository repository,
            LlmClient llmClient,
            LlmProperties llmProperties,
            ContextPlanner contextPlanner,
            ObjectMapper objectMapper,
            HybridRetrievalService hybridRetrievalService
    ) {
        this.repository = repository;
        this.llmClient = llmClient;
        this.llmProperties = llmProperties;
        this.contextPlanner = contextPlanner;
        this.objectMapper = objectMapper;
        this.hybridRetrievalService = hybridRetrievalService;
    }

    public StudyQaService(
            StudyRepository repository,
            LlmClient llmClient,
            LlmProperties llmProperties,
            HybridRetrievalService hybridRetrievalService
    ) {
        this(repository, llmClient, llmProperties, new ContextPlanner(llmClient, llmProperties, new ObjectMapper()),
                new ObjectMapper(), hybridRetrievalService);
    }

    public StudyQaService(StudyRepository repository, LlmClient llmClient, LlmProperties llmProperties) {
        this(repository, llmClient, llmProperties, null);
    }

    public record QaHistoryItem(
            long id,
            String bvid,
            String query,
            String answer,
            boolean refused,
            boolean degraded,
            boolean citationValid,
            List<EvidenceItem> citations,
            String intent,
            double latencyMs,
            int tokensIn,
            int tokensOut,
            String createdAt
    ) {
    }

    public record QaResponse(
            String query,
            String answer,
            boolean refused,
            boolean degraded,
            boolean citationValid,
            List<EvidenceItem> citations,
            List<String> invalidCitations,
            int tokensIn,
            int tokensOut,
            double latencyMs,
            ContextPlan.ContextPipelineMetrics pipeline
    ) {
    }

    public QaResponse answer(String query, String bvid, int topK) {
        long t0 = System.nanoTime();
        String effectiveBvid = normalizeScopeBvid(bvid);
        String historyScope = effectiveBvid == null ? "ALL" : effectiveBvid;
        List<StudyRepository.QaMessageRecord> recentHistory = loadRecentValidHistory(historyScope);

        ContextPlan plan = contextPlanner.planDeterministic(query, topK, llmProperties.maxContextChars());
        String searchQuery = expandFollowUpQuery(query, plan.rewrittenQuery(), recentHistory);

        List<SearchHit> hits = retrieveHits(searchQuery, plan.topK(), effectiveBvid);
        if (hits.isEmpty() && !searchQuery.equals(plan.rewrittenQuery())) {
            hits = retrieveHits(plan.rewrittenQuery(), plan.topK(), effectiveBvid);
        }
        if (hits.isEmpty()) {
            double latencyMs = elapsedMs(t0);
            ContextPlan.ContextPipelineMetrics metrics = new ContextPlan.ContextPipelineMetrics(
                    plan.intent().name(),
                    plan.fallbackUsed(),
                    plan.corrections(),
                    0,
                    0,
                    false,
                    0,
                    0
            );
            repository.logTrace("qa_refusal", query, List.of(), false, true, latencyMs, 0, 0);
            QaResponse resp = new QaResponse(
                    query, REFUSAL_NO_EVIDENCE, true, false, true,
                    List.of(), List.of(), 0, 0, latencyMs, metrics
            );
            persistQaMessage(effectiveBvid, resp);
            return resp;
        }

        EvidenceBundle bundle = ContextAssembler.assemble(hits, plan.maxContextChars());
        List<Long> retrievedIds = bundle.items().stream().map(EvidenceItem::chunkId).toList();

        List<SyllabusItem> syllabusContext = selectRelevantSyllabus(plan, effectiveBvid, query);
        List<WeaknessRecord> weaknessContext = selectRelevantWeaknesses(plan, effectiveBvid);

        ContextPlan.ContextPipelineMetrics metrics = new ContextPlan.ContextPipelineMetrics(
                plan.intent().name(),
                plan.fallbackUsed(),
                plan.corrections(),
                hits.size(),
                bundle.items().size(),
                bundle.budgetTruncated(),
                syllabusContext.size(),
                weaknessContext.size()
        );

        String multiSourceContext = ContextAssembler.toMultiSourcePromptContext(bundle, syllabusContext, weaknessContext);
        String historyBlock = formatHistoryBlock(query, recentHistory);
        String userPrompt = historyBlock + "用户问题/真题：\n" + query + "\n\n" + multiSourceContext;
        LlmClient.Request req = LlmClient.Request.text(
                List.of(LlmClient.Message.system(SYSTEM_PROMPT), LlmClient.Message.user(userPrompt)),
                0.2,
                800
        );

        try {
            LlmClient.Response llmResp = llmClient.chat(req);
            CitationValidator.ValidationResult validated = CitationValidator.validate(llmResp.content(), bundle);

            String finalAnswer = validated.sanitizedAnswer();
            boolean refused = finalAnswer.contains("证据不足") || finalAnswer.contains("无法回答");
            List<EvidenceItem> effectiveCitations = refused ? List.of() : validated.citedEvidences();
            double latencyMs = elapsedMs(t0);

            repository.logTrace(
                    "qa_answer:" + plan.intent().name(),
                    query,
                    retrievedIds,
                    false,
                    validated.valid(),
                    latencyMs,
                    llmResp.tokensIn(),
                    llmResp.tokensOut()
            );

            QaResponse resp = new QaResponse(
                    query,
                    finalAnswer,
                    refused,
                    false,
                    validated.valid(),
                    effectiveCitations,
                    validated.invalidCitations(),
                    llmResp.tokensIn(),
                    llmResp.tokensOut(),
                    latencyMs,
                    metrics
            );
            persistQaMessage(effectiveBvid, resp);
            return resp;
        } catch (LlmClient.LlmException e) {
            StringBuilder fallback = new StringBuilder("模型服务暂不可用（已自动降级为确定性检索定位）：\n");
            for (EvidenceItem item : bundle.items()) {
                fallback.append("- [").append(item.id()).append("] ")
                        .append(item.formatRange()).append("：")
                        .append(snippet(item.childText(), 90))
                        .append("\n");
            }
            double latencyMs = elapsedMs(t0);
            repository.logTrace("qa_degraded:" + plan.intent().name(), query, retrievedIds, true, true, latencyMs, 0, 0);

            QaResponse resp = new QaResponse(
                    query,
                    fallback.toString().trim(),
                    false,
                    true,
                    true,
                    bundle.items(),
                    List.of(),
                    0,
                    0,
                    latencyMs,
                    metrics
            );
            persistQaMessage(effectiveBvid, resp);
            return resp;
        }
    }

    public List<QaHistoryItem> getHistory(String bvid, int limit) {
        String scope = (bvid == null || bvid.isBlank()) ? "ALL" : bvid.trim();
        return repository.listQaMessages(scope, limit).stream()
                .map(rec -> new QaHistoryItem(
                        rec.id(),
                        rec.bvid(),
                        rec.query(),
                        rec.answer(),
                        rec.refused(),
                        rec.degraded(),
                        rec.citationValid(),
                        parseCitations(rec.citationsJson()),
                        rec.intent(),
                        rec.latencyMs(),
                        rec.tokensIn(),
                        rec.tokensOut(),
                        rec.createdAt()
                ))
                .toList();
    }

    private void persistQaMessage(String effectiveBvid, QaResponse resp) {
        String scope = effectiveBvid == null ? "ALL" : effectiveBvid;
        String citJson = "[]";
        try {
            citJson = objectMapper.writeValueAsString(resp.citations() == null ? List.of() : resp.citations());
        } catch (Exception ignored) {
            // keep empty list json
        }
        String intent = resp.pipeline() != null ? resp.pipeline().intent() : "";
        repository.saveQaMessage(new StudyRepository.QaMessageRecord(
                0L,
                scope,
                resp.query(),
                resp.answer(),
                resp.refused(),
                resp.degraded(),
                resp.citationValid(),
                citJson,
                intent,
                resp.latencyMs(),
                resp.tokensIn(),
                resp.tokensOut(),
                ""
        ));
    }

    private List<EvidenceItem> parseCitations(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<EvidenceItem>>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }

    private List<SyllabusItem> selectRelevantSyllabus(ContextPlan plan, String bvid, String query) {
        if (!plan.includeSyllabus() || bvid == null) {
            return List.of();
        }
        return repository.findCourseIdByBvid(bvid)
                .map(courseId -> {
                    List<SyllabusItem> all = repository.listSyllabusItems(courseId);
                    if (all.isEmpty()) {
                        return List.<SyllabusItem>of();
                    }
                    String qLower = query == null ? "" : query.toLowerCase(Locale.ROOT);
                    List<SyllabusItem> matched = all.stream()
                            .filter(it -> qLower.contains(it.topic().toLowerCase(Locale.ROOT))
                                    || containsTokenOverlap(qLower, it.topic() + " " + it.detail()))
                            .limit(4)
                            .toList();
                    return matched.isEmpty() ? all.stream().limit(3).toList() : matched;
                })
                .orElse(List.of());
    }

    private List<WeaknessRecord> selectRelevantWeaknesses(ContextPlan plan, String bvid) {
        if (!plan.includeWeaknesses()) {
            return List.of();
        }
        if (bvid == null) {
            return repository.listAllActiveWeaknesses(4).stream()
                    .map(w -> new WeaknessRecord(
                            w.id(), w.courseId(), w.courseTitle() + " · " + w.topic(),
                            w.question(), "", w.expectedPoints(), "active", w.wrongCount(),
                            null, w.jumpUrl(), w.updatedAt()
                    ))
                    .toList();
        }
        return repository.findCourseIdByBvid(bvid)
                .map(courseId -> repository.listWeaknesses(courseId, "active").stream().limit(4).toList())
                .orElse(List.of());
    }

    private static boolean containsTokenOverlap(String queryLower, String target) {
        if (target == null || target.isBlank()) {
            return false;
        }
        String tLower = target.toLowerCase(Locale.ROOT);
        for (String token : queryLower.split("[\\s,，。？?、]+")) {
            if (token.length() >= 2 && tLower.contains(token)) {
                return true;
            }
        }
        return false;
    }

    private List<SearchHit> retrieveHits(String query, int topK, String effectiveBvid) {
        if (hybridRetrievalService != null) {
            return hybridRetrievalService.search(query, topK, effectiveBvid).hits();
        }
        return repository.searchBm25(query, topK, effectiveBvid);
    }

    private List<StudyRepository.QaMessageRecord> loadRecentValidHistory(String scope) {
        return repository.listQaMessages(scope, 4).stream()
                .filter(m -> !m.refused())
                .toList();
    }

    static boolean isFollowUpQuery(String query) {
        if (query == null || query.isBlank()) {
            return false;
        }
        String q = query.trim().toLowerCase(Locale.ROOT);
        String[] markers = {
                "它", "这个", "那个", "上述", "上面", "刚才", "前面", "那怎么", "那如何",
                "怎么解决", "如何解决", "怎么破", "为什么会这样", "举个例子", "能再解释", "继续说", "还有呢", "详细说说"
        };
        for (String marker : markers) {
            if (q.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    static String expandFollowUpQuery(
            String originalQuery,
            String rewrittenQuery,
            List<StudyRepository.QaMessageRecord> recentHistory
    ) {
        if (recentHistory == null || recentHistory.isEmpty() || !isFollowUpQuery(originalQuery)) {
            return rewrittenQuery;
        }
        StudyRepository.QaMessageRecord last = recentHistory.get(recentHistory.size() - 1);
        String prevQuery = last.query() == null ? "" : last.query().trim();
        if (prevQuery.isEmpty()) {
            return rewrittenQuery;
        }
        return prevQuery + " " + rewrittenQuery;
    }

    private static String formatHistoryBlock(String currentQuery, List<StudyRepository.QaMessageRecord> recentHistory) {
        if (recentHistory == null || recentHistory.isEmpty() || !isFollowUpQuery(currentQuery)) {
            return "";
        }
        int start = Math.max(0, recentHistory.size() - 2);
        StringBuilder sb = new StringBuilder("【最近对话历史（仅用于理解追问指代，严禁当作 [E#] 视频证据引用）】\n");
        for (int i = start; i < recentHistory.size(); i++) {
            StudyRepository.QaMessageRecord m = recentHistory.get(i);
            sb.append("Q: ").append(snippet(m.query(), 100)).append("\n");
            sb.append("A: ").append(snippet(m.answer(), 160)).append("\n");
        }
        sb.append("\n");
        return sb.toString();
    }

    static String normalizeScopeBvid(String bvid) {
        if (bvid == null || bvid.isBlank() || "ALL".equalsIgnoreCase(bvid.trim())) {
            return null;
        }
        return bvid.trim();
    }

    private static double elapsedMs(long startNanos) {
        return Math.round(((System.nanoTime() - startNanos) / 1_000_000.0) * 100.0) / 100.0;
    }

    private static String snippet(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        return text.length() <= maxLen ? text : text.substring(0, maxLen) + "...";
    }
}
