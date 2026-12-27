package com.bilistudy.agent;

import com.bilistudy.config.LlmProperties;
import com.bilistudy.ingest.SyllabusParser;
import com.bilistudy.model.AlignmentRecord;
import com.bilistudy.model.SearchHit;
import com.bilistudy.model.SyllabusItem;
import com.bilistudy.runtime.EvidenceBundle;
import com.bilistudy.runtime.EvidenceItem;
import com.bilistudy.runtime.LlmClient;
import com.bilistudy.storage.StudyRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 考纲导入与“考点对齐 + 砍时长” Agent 工作流。
 */
@Service
public class SyllabusAlignmentService {

    private static final String ALIGN_SYSTEM_PROMPT = """
            你是课程考纲对齐助手。请判断给定考点是否在课程证据中被讲解，仅输出 JSON 对象：
            {
              "verdict": "must_watch" | "optional" | "not_covered",
              "evidence_id": "E1" 或 "",
              "relevance": 0.0 到 1.0 的数字,
              "reason": "不超过40字的简短说明"
            }
            规则：如果证据与考点无关，必须输出 verdict="not_covered" 且 evidence_id=""，绝不强行凑片段。
            """;

    private final StudyRepository repository;
    private final LlmClient llmClient;
    private final LlmProperties llmProperties;
    private final ObjectMapper objectMapper;

    public SyllabusAlignmentService(
            StudyRepository repository,
            LlmClient llmClient,
            LlmProperties llmProperties,
            ObjectMapper objectMapper
    ) {
        this.repository = repository;
        this.llmClient = llmClient;
        this.llmProperties = llmProperties;
        this.objectMapper = objectMapper;
    }

    public record AlignedTopicView(
            long syllabusItemId,
            String pageRef,
            String topic,
            String verdict,
            double relevance,
            String reason,
            EvidenceItem matchedEvidence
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

    public record SyllabusState(
            String bvid,
            List<SyllabusItem> items,
            AlignmentReport lastReport
    ) {
    }

    public SyllabusState getCourseSyllabusState(String bvid) {
        return repository.findCourseIdByBvid(bvid).map(courseId -> {
            List<SyllabusItem> syllabusItems = repository.listSyllabusItems(courseId);
            List<AlignmentRecord> savedAlignments = repository.listAlignments(courseId);
            if (syllabusItems.isEmpty() || savedAlignments.isEmpty()) {
                return new SyllabusState(bvid, syllabusItems, null);
            }
            Map<Long, AlignmentRecord> bySyllabusId = new java.util.LinkedHashMap<>();
            for (AlignmentRecord rec : savedAlignments) {
                bySyllabusId.put(rec.syllabusItemId(), rec);
            }

            List<AlignedTopicView> views = new ArrayList<>();
            Set<Long> mustWatchChunkIds = new LinkedHashSet<>();
            int mustWatch = 0;
            int optional = 0;
            int notCovered = 0;
            double mustWatchSec = 0.0;

            for (SyllabusItem item : syllabusItems) {
                AlignmentRecord rec = bySyllabusId.get(item.id());
                if (rec == null) {
                    continue;
                }
                EvidenceItem ev = null;
                if (rec.chunkId() != null) {
                    ev = repository.findChunkHitById(rec.chunkId())
                            .map(h -> new EvidenceItem(
                                    "E1", h.chunkId(), h.bvid(), h.partIndex(), h.videoTitle(),
                                    h.startSec(), h.endSec(), h.childText(), h.parentText(), h.jumpUrl()
                            ))
                            .orElse(null);
                }
                if (AlignmentRecord.VERDICT_MUST_WATCH.equals(rec.verdict()) && ev != null) {
                    mustWatch++;
                    if (mustWatchChunkIds.add(ev.chunkId())) {
                        mustWatchSec += Math.max(0.0, ev.endSec() - ev.startSec());
                    }
                } else if (AlignmentRecord.VERDICT_OPTIONAL.equals(rec.verdict()) && ev != null) {
                    optional++;
                } else {
                    notCovered++;
                }
                views.add(new AlignedTopicView(
                        item.id(), item.pageRef(), item.topic(), rec.verdict(), rec.relevance(), rec.reason(), ev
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

        List<AlignmentRecord> recordsToSave = new ArrayList<>();
        List<AlignedTopicView> views = new ArrayList<>();
        Set<Long> mustWatchChunkIds = new LinkedHashSet<>();

        int mustWatchCount = 0;
        int optionalCount = 0;
        int notCoveredCount = 0;
        double mustWatchDurationSec = 0.0;
        boolean anyDegraded = false;

        for (SyllabusItem item : syllabusItems) {
            String query = item.topic() + " " + item.detail();
            List<SearchHit> hits = repository.searchBm25(query, 3, bvid);

            if (hits.isEmpty()) {
                notCoveredCount++;
                recordsToSave.add(new AlignmentRecord(
                        null, item.id(), null, 0.0, AlignmentRecord.VERDICT_NOT_COVERED, "课程中未检索到该考点相关片段"
                ));
                views.add(new AlignedTopicView(
                        item.id(), item.pageRef(), item.topic(),
                        AlignmentRecord.VERDICT_NOT_COVERED, 0.0, "课程中未检索到该考点相关片段", null
                ));
                continue;
            }

            EvidenceBundle bundle = ContextAssembler.assemble(hits, Math.min(4000, llmProperties.maxContextChars()));
            Map<String, EvidenceItem> byId = bundle.byId();

            String verdict = AlignmentRecord.VERDICT_MUST_WATCH;
            double relevance = 0.7;
            String reason = "命中课程高相关片段";
            EvidenceItem chosen = bundle.items().get(0);

            try {
                String userPrompt = "考点：" + item.topic() + "（" + item.detail() + "）\n\n课程候选证据：\n" + bundle.toPromptContext();
                LlmClient.Response resp = llmClient.chat(LlmClient.Request.json(
                        List.of(LlmClient.Message.system(ALIGN_SYSTEM_PROMPT), LlmClient.Message.user(userPrompt)),
                        0.1,
                        250
                ));
                JsonNode node = objectMapper.readTree(extractJson(resp.content()));
                String rawVerdict = node.path("verdict").asText("");
                String evId = node.path("evidence_id").asText("").trim().toUpperCase();
                relevance = Math.max(0.0, Math.min(1.0, node.path("relevance").asDouble(0.7)));
                reason = node.path("reason").asText(reason);

                if (AlignmentRecord.VERDICT_NOT_COVERED.equals(rawVerdict) || evId.isEmpty()) {
                    verdict = AlignmentRecord.VERDICT_NOT_COVERED;
                    chosen = null;
                    relevance = 0.0;
                } else {
                    EvidenceItem verified = byId.get(evId);
                    if (verified == null) {
                        // 确定性拦截：模型输出了不存在的 evidence_id，回退为未覆盖或最高分真实证据
                        anyDegraded = true;
                        verdict = AlignmentRecord.VERDICT_OPTIONAL;
                        chosen = bundle.items().get(0);
                        reason = "模型引用编号越界，已确定性校验回退至最高分证据";
                    } else {
                        chosen = verified;
                        verdict = AlignmentRecord.VERDICT_OPTIONAL.equals(rawVerdict)
                                ? AlignmentRecord.VERDICT_OPTIONAL
                                : AlignmentRecord.VERDICT_MUST_WATCH;
                    }
                }
            } catch (Exception e) {
                anyDegraded = true;
                verdict = AlignmentRecord.VERDICT_MUST_WATCH;
                chosen = bundle.items().get(0);
                reason = "模型判定不可用，已降级为 BM25 词法命中";
            }

            if (AlignmentRecord.VERDICT_MUST_WATCH.equals(verdict) && chosen != null) {
                mustWatchCount++;
                if (mustWatchChunkIds.add(chosen.chunkId())) {
                    mustWatchDurationSec += Math.max(0.0, chosen.endSec() - chosen.startSec());
                }
            } else if (AlignmentRecord.VERDICT_OPTIONAL.equals(verdict) && chosen != null) {
                optionalCount++;
            } else {
                notCoveredCount++;
            }

            recordsToSave.add(new AlignmentRecord(
                    null,
                    item.id(),
                    chosen != null ? chosen.chunkId() : null,
                    relevance,
                    verdict,
                    reason
            ));
            views.add(new AlignedTopicView(
                    item.id(), item.pageRef(), item.topic(), verdict, relevance, reason, chosen
            ));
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
}
