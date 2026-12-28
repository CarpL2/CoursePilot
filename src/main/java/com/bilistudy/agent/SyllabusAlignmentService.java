package com.bilistudy.agent;

import com.bilistudy.config.LlmProperties;
import com.bilistudy.ingest.SyllabusParser;
import com.bilistudy.model.AlignmentRecord;
import com.bilistudy.model.SearchHit;
import com.bilistudy.model.SyllabusItem;
import com.bilistudy.retrieval.HybridRetrievalService;
import com.bilistudy.runtime.EvidenceBundle;
import com.bilistudy.runtime.EvidenceItem;
import com.bilistudy.runtime.LlmClient;
import com.bilistudy.storage.StudyRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 考纲导入、“考点对齐 + 砍时长（概念段/例题段多片段 + 并发提速）”与“按需前置概念追溯”工作流。
 */
@Service
public class SyllabusAlignmentService {

    private static final String ALIGN_SYSTEM_PROMPT = """
            你是课程考纲对齐助手。请判断给定考点是否在课程证据中被讲解，仅输出 JSON 对象：
            {
              "verdict": "must_watch" | "optional" | "not_covered",
              "evidence_id": "E1" 或 "",
              "example_evidence_id": "E2" 或 "",
              "relevance": 0.0 到 1.0 的数字,
              "reason": "不超过40字的简短说明"
            }
            规则：
            1. evidence_id 填最核心的概念/原理讲解片段；如果候选证据中还有同一考点的典型例题/真题演练片段，可填入 example_evidence_id（没有则留空 ""）。
            2. 如果证据与考点无关，必须输出 verdict="not_covered" 且 evidence_id=""，绝不强行凑片段。
            """;

    private static final String PREREQ_EXTRACT_PROMPT = """
            你是课程前置概念分析助手。请严格只基于下面这段课程字幕原文，找出老师直接使用了、但本段未展开解释的 1~2 个关键前置专业术语（例如老师直接提到某个概念或说“上节课讲过的XX”）。
            仅输出 JSON：
            {
              "prerequisites": [
                {"term": "前置术语名称", "brief_explanation": "不超过50字的极简背景速补（仅当本课前面未讲时展示）"}
              ]
            }
            规则：如果本段内容自洽、没有明显未定义的前置术语，必须输出 {"prerequisites": []}，严禁凭空脑补！
            """;

    private static final Pattern EXAMPLE_CUE_PATTERN = Pattern.compile(
            "(例题|真题|考题|来看一道|做一道|算一遍|计算题|实战|演练|演示|demo|案例|举个例子|这道题|考过)",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern TECH_TERM_PATTERN = Pattern.compile("\\b[A-Z][A-Za-z0-9+\\-]{1,14}\\b");

    private final StudyRepository repository;
    private final LlmClient llmClient;
    private final LlmProperties llmProperties;
    private final ObjectMapper objectMapper;
    private final HybridRetrievalService hybridRetrievalService;
    private final int alignmentConcurrency;
    private final ExecutorService alignExecutor = Executors.newFixedThreadPool(4);

    @Autowired
    public SyllabusAlignmentService(
            StudyRepository repository,
            LlmClient llmClient,
            LlmProperties llmProperties,
            ObjectMapper objectMapper,
            HybridRetrievalService hybridRetrievalService
    ) {
        this(repository, llmClient, llmProperties, objectMapper, hybridRetrievalService, 4);
    }

    public SyllabusAlignmentService(
            StudyRepository repository,
            LlmClient llmClient,
            LlmProperties llmProperties,
            ObjectMapper objectMapper
    ) {
        this(repository, llmClient, llmProperties, objectMapper, null, 1);
    }

    public SyllabusAlignmentService(
            StudyRepository repository,
            LlmClient llmClient,
            LlmProperties llmProperties,
            ObjectMapper objectMapper,
            HybridRetrievalService hybridRetrievalService,
            int alignmentConcurrency
    ) {
        this.repository = repository;
        this.llmClient = llmClient;
        this.llmProperties = llmProperties;
        this.objectMapper = objectMapper;
        this.hybridRetrievalService = hybridRetrievalService;
        this.alignmentConcurrency = Math.max(1, alignmentConcurrency);
    }

    public record AlignedSegment(
            String role,
            EvidenceItem evidence
    ) {
    }

    public record AlignedTopicView(
            long syllabusItemId,
            String pageRef,
            String topic,
            String verdict,
            double relevance,
            String reason,
            EvidenceItem matchedEvidence,
            List<AlignedSegment> matchedSegments
    ) {
    }

    public record AlignmentReport(
            String bvid,
            int totalTopics,
            int mustWatchCount,
            int optionalCount,
            int notCoveredCount,
            double courseTotalDurationSec,
            double mustWatchDurationSec,
            double savedPercent,
            boolean degraded,
            List<AlignedTopicView> items
    ) {
    }

    public record SyllabusState(
            String bvid,
            List<SyllabusItem> items,
            AlignmentReport lastReport
    ) {
    }

    public record PrereqItem(
            String term,
            String sourceType,
            String explanation,
            EvidenceItem evidence
    ) {
    }

    public record PrereqTraceResult(
            String bvid,
            int currentPartIndex,
            long chunkId,
            List<PrereqItem> prerequisites,
            boolean degraded
    ) {
    }

    private record SingleTopicOutcome(
            List<AlignmentRecord> records,
            AlignedTopicView view,
            boolean degraded
    ) {
    }

    public List<SyllabusItem> importTextSyllabus(String bvid, String courseTitle, String sourceFile, String content) {
        long courseId = repository.findCourseIdByBvid(bvid)
                .orElseGet(() -> repository.upsertCourse(bvid, courseTitle == null ? bvid : courseTitle, 0.0));
        List<SyllabusItem> parsed = SyllabusParser.parseMarkdownOrText(content, sourceFile);
        return repository.replaceSyllabusItems(courseId, sourceFile, parsed);
    }

    public List<SyllabusItem> importPdfSyllabus(String bvid, String courseTitle, String sourceFile, byte[] pdfBytes) throws IOException {
        long courseId = repository.findCourseIdByBvid(bvid)
                .orElseGet(() -> repository.upsertCourse(bvid, courseTitle == null ? bvid : courseTitle, 0.0));
        List<SyllabusItem> parsed = SyllabusParser.parsePdfBytes(pdfBytes, sourceFile);
        return repository.replaceSyllabusItems(courseId, sourceFile, parsed);
    }

    public SyllabusState getCourseSyllabusState(String bvid) {
        return repository.findCourseIdByBvid(bvid).map(courseId -> {
            List<SyllabusItem> syllabusItems = repository.listSyllabusItems(courseId);
            List<AlignmentRecord> savedAlignments = repository.listAlignments(courseId);
            if (syllabusItems.isEmpty() || savedAlignments.isEmpty()) {
                return new SyllabusState(bvid, syllabusItems, null);
            }
            Map<Long, List<AlignmentRecord>> bySyllabusId = new LinkedHashMap<>();
            for (AlignmentRecord rec : savedAlignments) {
                bySyllabusId.computeIfAbsent(rec.syllabusItemId(), k -> new ArrayList<>()).add(rec);
            }

            List<AlignedTopicView> views = new ArrayList<>();
            Set<Long> mustWatchChunkIds = new LinkedHashSet<>();
            int mustWatch = 0;
            int optional = 0;
            int notCovered = 0;
            double mustWatchSec = 0.0;

            for (SyllabusItem item : syllabusItems) {
                List<AlignmentRecord> recs = bySyllabusId.get(item.id());
                if (recs == null || recs.isEmpty()) {
                    continue;
                }
                AlignmentRecord primaryRec = recs.get(0);
                List<AlignedSegment> segments = new ArrayList<>();
                int evIdx = 1;
                for (AlignmentRecord rec : recs) {
                    if (rec.chunkId() == null) {
                        continue;
                    }
                    int idxSnapshot = evIdx;
                    EvidenceItem ev = repository.findChunkHitById(rec.chunkId())
                            .map(h -> new EvidenceItem(
                                    "E" + idxSnapshot, h.chunkId(), h.bvid(), h.partIndex(), h.videoTitle(),
                                    h.startSec(), h.endSec(), h.childText(), h.parentText(), h.jumpUrl()
                            ))
                            .orElse(null);
                    if (ev != null) {
                        segments.add(new AlignedSegment(rec.segmentRole(), ev));
                        evIdx++;
                    }
                }
                EvidenceItem primaryEv = segments.isEmpty() ? null : segments.get(0).evidence();

                if (AlignmentRecord.VERDICT_MUST_WATCH.equals(primaryRec.verdict()) && primaryEv != null) {
                    mustWatch++;
                    for (AlignedSegment seg : segments) {
                        if (mustWatchChunkIds.add(seg.evidence().chunkId())) {
                            mustWatchSec += Math.max(0.0, seg.evidence().endSec() - seg.evidence().startSec());
                        }
                    }
                } else if (AlignmentRecord.VERDICT_OPTIONAL.equals(primaryRec.verdict()) && primaryEv != null) {
                    optional++;
                } else {
                    notCovered++;
                }
                views.add(new AlignedTopicView(
                        item.id(), item.pageRef(), item.topic(), primaryRec.verdict(),
                        primaryRec.relevance(), primaryRec.reason(), primaryEv, List.copyOf(segments)
                ));
            }
            double totalDur = repository.getCourseTotalDuration(courseId);
            double savedPct = totalDur > 0
                    ? Math.max(0.0, Math.round((1.0 - Math.min(1.0, mustWatchSec / totalDur)) * 1000.0) / 10.0)
                    : 0.0;
            AlignmentReport report = views.isEmpty() ? null : new AlignmentReport(
                    bvid, syllabusItems.size(), mustWatch, optional, notCovered,
                    totalDur, Math.round(mustWatchSec * 10.0) / 10.0, savedPct, false, views
            );
            return new SyllabusState(bvid, syllabusItems, report);
        }).orElse(new SyllabusState(bvid, List.of(), null));
    }

    public void clearSyllabus(String bvid) {
        repository.findCourseIdByBvid(bvid).ifPresent(repository::clearSyllabusItems);
    }

    public AlignmentReport alignCourse(String bvid) {
        long courseId = repository.findCourseIdByBvid(bvid)
                .orElseThrow(() -> new IllegalArgumentException("Course not found: " + bvid));
        List<SyllabusItem> syllabusItems = repository.listSyllabusItems(courseId);

        List<SingleTopicOutcome> outcomes = executeTopicAlignments(bvid, syllabusItems);

        List<AlignmentRecord> recordsToSave = new ArrayList<>();
        List<AlignedTopicView> views = new ArrayList<>();
        Set<Long> mustWatchChunkIds = new LinkedHashSet<>();

        int mustWatchCount = 0;
        int optionalCount = 0;
        int notCoveredCount = 0;
        double mustWatchDurationSec = 0.0;
        boolean anyDegraded = false;

        for (SingleTopicOutcome outcome : outcomes) {
            if (outcome.degraded()) {
                anyDegraded = true;
            }
            recordsToSave.addAll(outcome.records());
            AlignedTopicView view = outcome.view();
            views.add(view);

            if (AlignmentRecord.VERDICT_MUST_WATCH.equals(view.verdict()) && !view.matchedSegments().isEmpty()) {
                mustWatchCount++;
                for (AlignedSegment seg : view.matchedSegments()) {
                    if (mustWatchChunkIds.add(seg.evidence().chunkId())) {
                        mustWatchDurationSec += Math.max(0.0, seg.evidence().endSec() - seg.evidence().startSec());
                    }
                }
            } else if (AlignmentRecord.VERDICT_OPTIONAL.equals(view.verdict()) && !view.matchedSegments().isEmpty()) {
                optionalCount++;
            } else {
                notCoveredCount++;
            }
        }

        repository.replaceAlignments(courseId, recordsToSave);

        double totalDuration = repository.getCourseTotalDuration(courseId);
        double savedPercent = totalDuration > 0
                ? Math.max(0.0, Math.round((1.0 - Math.min(1.0, mustWatchDurationSec / totalDuration)) * 1000.0) / 10.0)
                : 0.0;

        return new AlignmentReport(
                bvid,
                syllabusItems.size(),
                mustWatchCount,
                optionalCount,
                notCoveredCount,
                totalDuration,
                Math.round(mustWatchDurationSec * 10.0) / 10.0,
                savedPercent,
                anyDegraded,
                views
        );
    }

    /**
     * 按需前置概念追溯（克制无重图方案）：
     * 1. 仅分析当前片段真实字幕原文，提取 1~2 个未在当前段定义的术语；
     * 2. 严格在 part_index < currentPartIndex 的前序分 P 中校验检索：
     *    - 高置信命中前序分 P -> 返回精确跳转卡片（in_course）
     *    - 前序分 P 未讲解 -> 返回纯文字速补卡片，绝不编造视频时间戳（external）
     */
    public PrereqTraceResult tracePrerequisites(String bvid, long chunkId) {
        SearchHit current = repository.findChunkHitById(chunkId)
                .orElseThrow(() -> new IllegalArgumentException("Chunk not found: " + chunkId));
        String targetBvid = (bvid == null || bvid.isBlank()) ? current.bvid() : bvid;
        int curPart = current.partIndex();

        record ExtractedPrereq(String term, String briefExplanation) {
        }
        List<ExtractedPrereq> candidates = new ArrayList<>();
        boolean degraded = false;

        try {
            String contextText = "当前片段（P" + curPart + " 《" + current.videoTitle() + "》）：\n"
                    + current.childText()
                    + (current.parentText() != null && !current.parentText().equals(current.childText())
                    ? "\n相邻上下文：" + ContextAssembler.extractCenteredWindow(current.parentText(), current.childText(), 600)
                    : "");
            LlmClient.Response resp = llmClient.chat(LlmClient.Request.json(
                    List.of(LlmClient.Message.system(PREREQ_EXTRACT_PROMPT), LlmClient.Message.user(contextText)),
                    0.1,
                    300
            ));
            JsonNode root = objectMapper.readTree(extractJson(resp.content()));
            JsonNode arr = root.path("prerequisites");
            if (arr.isArray()) {
                for (JsonNode item : arr) {
                    String term = item.path("term").asText("").trim();
                    String brief = item.path("brief_explanation").asText("").trim();
                    if (!term.isEmpty() && candidates.size() < 2) {
                        candidates.add(new ExtractedPrereq(term, brief));
                    }
                }
            }
        } catch (Exception e) {
            degraded = true;
            // 降级提取原文中的英文专业缩写作为候选术语
            Matcher m = TECH_TERM_PATTERN.matcher(current.childText() == null ? "" : current.childText());
            Set<String> seen = new LinkedHashSet<>();
            while (m.find() && seen.size() < 2) {
                String t = m.group();
                if (seen.add(t)) {
                    candidates.add(new ExtractedPrereq(t, "模型暂不可用，请结合讲义或前序视频复习该术语。"));
                }
            }
        }

        List<PrereqItem> results = new ArrayList<>();
        for (ExtractedPrereq cand : candidates) {
            List<SearchHit> priorHits = searchPriorParts(cand.term(), targetBvid, curPart);
            if (!priorHits.isEmpty()) {
                SearchHit best = priorHits.get(0);
                EvidenceItem ev = new EvidenceItem(
                        "P1", best.chunkId(), best.bvid(), best.partIndex(), best.videoTitle(),
                        best.startSec(), best.endSec(), best.childText(), best.parentText(), best.jumpUrl()
                );
                results.add(new PrereqItem(
                        cand.term(),
                        "in_course",
                        "前序第 P" + best.partIndex() + " 集讲解过「" + cand.term() + "」，建议先快速回顾此片段",
                        ev
                ));
            } else {
                String explanation = cand.briefExplanation().isBlank()
                        ? "当前课程前序分 P 未单独展开「" + cand.term() + "」，建议先查阅教材或课外基础定义。"
                        : cand.briefExplanation();
                results.add(new PrereqItem(cand.term(), "external", explanation, null));
            }
        }

        return new PrereqTraceResult(targetBvid, curPart, chunkId, List.copyOf(results), degraded);
    }

    private List<SearchHit> searchPriorParts(String term, String bvid, int currentPartIndex) {
        if (currentPartIndex <= 1) {
            return List.of();
        }
        if (hybridRetrievalService != null) {
            return hybridRetrievalService.searchBeforePart(term, 2, bvid, currentPartIndex).hits();
        }
        return repository.searchBm25(term, 12, bvid).stream()
                .filter(h -> h.partIndex() < currentPartIndex)
                .limit(2)
                .toList();
    }

    private List<SingleTopicOutcome> executeTopicAlignments(String bvid, List<SyllabusItem> items) {
        if (items.size() <= 1 || alignmentConcurrency <= 1) {
            List<SingleTopicOutcome> list = new ArrayList<>(items.size());
            for (SyllabusItem item : items) {
                list.add(alignSingleTopic(bvid, item));
            }
            return list;
        }
        List<Callable<SingleTopicOutcome>> tasks = items.stream()
                .map(item -> (Callable<SingleTopicOutcome>) () -> alignSingleTopic(bvid, item))
                .toList();
        try {
            List<Future<SingleTopicOutcome>> futures = alignExecutor.invokeAll(tasks);
            List<SingleTopicOutcome> results = new ArrayList<>(futures.size());
            for (Future<SingleTopicOutcome> f : futures) {
                results.add(f.get());
            }
            return results;
        } catch (Exception e) {
            // 并发调度异常时安全回退顺序执行
            List<SingleTopicOutcome> fallback = new ArrayList<>(items.size());
            for (SyllabusItem item : items) {
                fallback.add(alignSingleTopic(bvid, item));
            }
            return fallback;
        }
    }

    private SingleTopicOutcome alignSingleTopic(String bvid, SyllabusItem item) {
        String query = item.topic() + " " + item.detail();
        List<SearchHit> rawHits = hybridRetrievalService != null
                ? hybridRetrievalService.search(query, 6, bvid).hits()
                : repository.searchBm25(query, 6, bvid);
        List<SearchHit> hits = deduplicateNearbyHits(rawHits, 4);

        if (hits.isEmpty()) {
            AlignmentRecord rec = new AlignmentRecord(
                    null, item.id(), null, 0.0,
                    AlignmentRecord.VERDICT_NOT_COVERED, "课程中未检索到该考点相关片段", AlignmentRecord.ROLE_CONCEPT
            );
            AlignedTopicView view = new AlignedTopicView(
                    item.id(), item.pageRef(), item.topic(),
                    AlignmentRecord.VERDICT_NOT_COVERED, 0.0, "课程中未检索到该考点相关片段", null, List.of()
            );
            return new SingleTopicOutcome(List.of(rec), view, false);
        }

        EvidenceBundle bundle = ContextAssembler.assemble(hits, Math.min(4500, llmProperties.maxContextChars()));
        Map<String, EvidenceItem> byId = bundle.byId();

        String verdict = AlignmentRecord.VERDICT_MUST_WATCH;
        double relevance = 0.7;
        String reason = "命中课程高相关片段";
        EvidenceItem primary = bundle.items().get(0);
        EvidenceItem exampleEv = null;
        boolean degraded = false;

        try {
            String userPrompt = "考点：" + item.topic() + "（" + item.detail() + "）\n\n课程候选证据：\n" + bundle.toPromptContext();
            LlmClient.Response resp = llmClient.chat(LlmClient.Request.json(
                    List.of(LlmClient.Message.system(ALIGN_SYSTEM_PROMPT), LlmClient.Message.user(userPrompt)),
                    0.1,
                    280
            ));
            JsonNode node = objectMapper.readTree(extractJson(resp.content()));
            String rawVerdict = node.path("verdict").asText("");
            String evId = node.path("evidence_id").asText("").trim().toUpperCase(Locale.ROOT);
            String exampleId = node.path("example_evidence_id").asText("").trim().toUpperCase(Locale.ROOT);
            relevance = Math.max(0.0, Math.min(1.0, node.path("relevance").asDouble(0.7)));
            reason = node.path("reason").asText(reason);

            if (AlignmentRecord.VERDICT_NOT_COVERED.equals(rawVerdict) || evId.isEmpty()) {
                verdict = AlignmentRecord.VERDICT_NOT_COVERED;
                primary = null;
                relevance = 0.0;
            } else {
                EvidenceItem verified = byId.get(evId);
                if (verified == null) {
                    degraded = true;
                    verdict = AlignmentRecord.VERDICT_OPTIONAL;
                    primary = bundle.items().get(0);
                    reason = "模型引用编号越界，已确定性校验回退至最高分证据";
                } else {
                    primary = verified;
                    verdict = AlignmentRecord.VERDICT_OPTIONAL.equals(rawVerdict)
                            ? AlignmentRecord.VERDICT_OPTIONAL
                            : AlignmentRecord.VERDICT_MUST_WATCH;
                    if (!exampleId.isEmpty() && !exampleId.equals(evId)) {
                        exampleEv = byId.get(exampleId);
                    }
                }
            }
        } catch (Exception e) {
            degraded = true;
            verdict = AlignmentRecord.VERDICT_MUST_WATCH;
            primary = bundle.items().get(0);
            reason = "模型判定不可用，已降级为检索命中";
        }

        List<AlignedSegment> matchedSegments = new ArrayList<>();
        List<AlignmentRecord> records = new ArrayList<>();

        if (primary == null || AlignmentRecord.VERDICT_NOT_COVERED.equals(verdict)) {
            records.add(new AlignmentRecord(
                    null, item.id(), null, 0.0,
                    AlignmentRecord.VERDICT_NOT_COVERED, reason, AlignmentRecord.ROLE_CONCEPT
            ));
            AlignedTopicView view = new AlignedTopicView(
                    item.id(), item.pageRef(), item.topic(),
                    AlignmentRecord.VERDICT_NOT_COVERED, 0.0, reason, null, List.of()
            );
            return new SingleTopicOutcome(records, view, degraded);
        }

        String primaryRole = isExampleSegment(primary.childText())
                ? AlignmentRecord.ROLE_EXAMPLE
                : AlignmentRecord.ROLE_CONCEPT;
        matchedSegments.add(new AlignedSegment(primaryRole, primary));
        records.add(new AlignmentRecord(
                null, item.id(), primary.chunkId(), relevance, verdict, reason, primaryRole
        ));

        // 互补片段自动补全：若主段是概念段，自动查找高相关例题段（或反之）
        if (exampleEv == null && bundle.items().size() > 1) {
            String wantedRole = AlignmentRecord.ROLE_CONCEPT.equals(primaryRole)
                    ? AlignmentRecord.ROLE_EXAMPLE
                    : AlignmentRecord.ROLE_CONCEPT;
            for (EvidenceItem cand : bundle.items()) {
                if (cand.chunkId() == primary.chunkId()) {
                    continue;
                }
                boolean candIsExample = isExampleSegment(cand.childText());
                if ((AlignmentRecord.ROLE_EXAMPLE.equals(wantedRole) && candIsExample)
                        || (AlignmentRecord.ROLE_CONCEPT.equals(wantedRole) && !candIsExample)) {
                    exampleEv = cand;
                    break;
                }
            }
        }

        if (exampleEv != null && exampleEv.chunkId() != primary.chunkId()) {
            String secondRole = AlignmentRecord.ROLE_CONCEPT.equals(primaryRole)
                    ? AlignmentRecord.ROLE_EXAMPLE
                    : AlignmentRecord.ROLE_CONCEPT;
            matchedSegments.add(new AlignedSegment(secondRole, exampleEv));
            records.add(new AlignmentRecord(
                    null, item.id(), exampleEv.chunkId(), Math.max(0.5, relevance - 0.1), verdict, reason, secondRole
            ));
        }

        AlignedTopicView view = new AlignedTopicView(
                item.id(), item.pageRef(), item.topic(), verdict, relevance, reason,
                primary, List.copyOf(matchedSegments)
        );
        return new SingleTopicOutcome(records, view, degraded);
    }

    static boolean isExampleSegment(String text) {
        return text != null && EXAMPLE_CUE_PATTERN.matcher(text).find();
    }

    static List<SearchHit> deduplicateNearbyHits(List<SearchHit> hits, int maxCount) {
        List<SearchHit> distinct = new ArrayList<>();
        for (SearchHit hit : hits) {
            boolean overlaps = distinct.stream().anyMatch(existing ->
                    existing.partIndex() == hit.partIndex()
                            && Math.abs(existing.startSec() - hit.startSec()) < 30.0
            );
            if (!overlaps) {
                distinct.add(hit);
                if (distinct.size() >= maxCount) {
                    break;
                }
            }
        }
        return distinct;
    }

    static String extractJson(String content) {
        if (content == null) {
            return "{}";
        }
        String trimmed = content.trim();
        int start = trimmed.indexOf('{');
        int end = trimmed.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return trimmed.substring(start, end + 1);
        }
        return trimmed;
    }

    @PreDestroy
    public void shutdown() {
        alignExecutor.shutdownNow();
    }
}
