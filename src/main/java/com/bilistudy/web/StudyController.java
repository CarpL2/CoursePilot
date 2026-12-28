package com.bilistudy.web;

import com.bilistudy.agent.GlossaryGeneratorService;
import com.bilistudy.agent.QuizAndMemoryService;
import com.bilistudy.agent.StudyQaService;
import com.bilistudy.agent.SyllabusAlignmentService;
import com.bilistudy.ingest.TerminologyPolisher;
import com.bilistudy.model.IngestResult;
import com.bilistudy.model.SearchHit;
import com.bilistudy.model.SyllabusItem;
import com.bilistudy.model.WeaknessRecord;
import com.bilistudy.service.AsyncIngestService;
import com.bilistudy.service.StudyIndexService;
import com.bilistudy.storage.StudyRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 本地 Web API 入口（同时兼容前端页面上传、考纲 PDF 导入与未来浏览器插件直接推送字幕）。
 */
@RestController
@RequestMapping("/api")
public class StudyController {

    private final StudyIndexService indexService;
    private final StudyQaService qaService;
    private final SyllabusAlignmentService syllabusAlignmentService;
    private final GlossaryGeneratorService glossaryGeneratorService;
    private final AsyncIngestService asyncIngestService;
    private final QuizAndMemoryService quizAndMemoryService;
    private final StudyRepository repository;

    public StudyController(
            StudyIndexService indexService,
            StudyQaService qaService,
            SyllabusAlignmentService syllabusAlignmentService,
            GlossaryGeneratorService glossaryGeneratorService,
            AsyncIngestService asyncIngestService,
            QuizAndMemoryService quizAndMemoryService,
            StudyRepository repository
    ) {
        this.indexService = indexService;
        this.qaService = qaService;
        this.syllabusAlignmentService = syllabusAlignmentService;
        this.glossaryGeneratorService = glossaryGeneratorService;
        this.asyncIngestService = asyncIngestService;
        this.quizAndMemoryService = quizAndMemoryService;
        this.repository = repository;
    }

    public record IngestSrtRequest(
            String bvid,
            String courseTitle,
            int partIndex,
            String videoTitle,
            String subSource,
            String srtContent,
            Boolean usePolish
    ) {
    }

    public record QaRequest(
            String query,
            String bvid,
            Integer topK
    ) {
    }

    public record SyllabusImportTextRequest(
            String bvid,
            String courseTitle,
            String sourceFile,
            String content
    ) {
    }

    public record AlignRequest(String bvid) {
    }

    public record PrereqTraceRequest(String bvid, long chunkId) {
    }

    public record GlossaryGenerateRequest(String bvid, List<String> contextHints) {
    }

    public record BiliIngestRequest(String url, String courseTitle, Integer maxParts) {
    }

    public record ExamDateRequest(String examDate) {
    }

    public record ExamCourseCard(
            long id,
            String bvid,
            String title,
            String examDate,
            Long daysLeft,
            int videoCount,
            int chunkCount,
            double totalDurationSec,
            double mustWatchDurationSec,
            double savedPercent,
            int syllabusTopicCount,
            int activeWeaknessCount
    ) {
    }

    public record ExamOverviewResponse(
            int totalCourses,
            double totalDurationSec,
            double totalMustWatchDurationSec,
            double overallSavedPercent,
            int totalActiveWeaknesses,
            List<ExamCourseCard> courses,
            List<StudyRepository.CrossCourseWeakness> topWeaknesses
    ) {
    }

    public record QuizGenerateRequest(String bvid, String topic, Integer count) {
    }

    public record QuizGradeRequest(
            String bvid,
            String topic,
            String question,
            String expectedPoints,
            String userAnswer,
            Long evidenceChunkId,
            String jumpUrl
    ) {
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return Map.of("status", "ok", "service", "CoursePilot");
    }

    @GetMapping("/courses")
    public List<StudyRepository.CourseSummary> listCourses() {
        return repository.listCourses();
    }

    @DeleteMapping("/courses/{bvid}")
    public Map<String, Object> deleteCourse(@PathVariable("bvid") String bvid) {
        boolean deleted = repository.deleteCourse(bvid);
        return Map.of("bvid", bvid, "deleted", deleted);
    }

    @PatchMapping("/courses/{bvid}/exam-date")
    public Map<String, Object> updateExamDate(
            @PathVariable("bvid") String bvid,
            @RequestBody ExamDateRequest req
    ) {
        String date = req == null || req.examDate() == null ? "" : req.examDate().trim();
        boolean updated = repository.updateCourseExamDate(bvid, date);
        return Map.of("bvid", bvid, "examDate", date, "updated", updated);
    }

    @GetMapping("/exam/overview")
    public ExamOverviewResponse getExamOverview() {
        List<StudyRepository.CourseSummary> courses = repository.listCourses();
        LocalDate today = LocalDate.now();
        List<ExamCourseCard> cards = new ArrayList<>();
        double totalDur = 0.0;
        double totalMustWatch = 0.0;
        int totalActiveWeak = 0;

        for (StudyRepository.CourseSummary c : courses) {
            SyllabusAlignmentService.SyllabusState state = syllabusAlignmentService.getCourseSyllabusState(c.bvid());
            int topicCount = state.items().size();
            double courseTotal = c.totalDuration();
            double mustWatch = courseTotal;
            double savedPct = 0.0;
            if (state.lastReport() != null && state.lastReport().totalTopics() > 0) {
                mustWatch = state.lastReport().mustWatchDurationSec();
                savedPct = state.lastReport().savedPercent();
            }
            int activeWeak = repository.listWeaknesses(c.id(), "active").size();

            Long daysLeft = null;
            if (c.examDate() != null && !c.examDate().isBlank()) {
                try {
                    daysLeft = ChronoUnit.DAYS.between(today, LocalDate.parse(c.examDate().trim()));
                } catch (Exception ignored) {
                    // ignore invalid date string
                }
            }

            totalDur += courseTotal;
            totalMustWatch += mustWatch;
            totalActiveWeak += activeWeak;

            cards.add(new ExamCourseCard(
                    c.id(),
                    c.bvid(),
                    c.title(),
                    c.examDate(),
                    daysLeft,
                    c.videoCount(),
                    c.chunkCount(),
                    Math.round(courseTotal * 100.0) / 100.0,
                    Math.round(mustWatch * 100.0) / 100.0,
                    savedPct,
                    topicCount,
                    activeWeak
            ));
        }

        double overallSaved = totalDur > 0.0
                ? Math.round(Math.max(0.0, (1.0 - totalMustWatch / totalDur)) * 1000.0) / 10.0
                : 0.0;

        return new ExamOverviewResponse(
                cards.size(),
                Math.round(totalDur * 100.0) / 100.0,
                Math.round(totalMustWatch * 100.0) / 100.0,
                overallSaved,
                totalActiveWeak,
                cards,
                repository.listAllActiveWeaknesses(20)
        );
    }

    @PostMapping("/ingest/bili")
    public AsyncIngestService.IngestJob ingestBilibiliUrl(@RequestBody BiliIngestRequest req) {
        int maxParts = req.maxParts() == null ? 1 : req.maxParts();
        return asyncIngestService.submitBilibiliUrl(req.url(), req.courseTitle(), null, null, maxParts);
    }

    @GetMapping("/ingest/jobs/{jobId}")
    public AsyncIngestService.IngestJob getIngestJob(@PathVariable("jobId") String jobId) {
        return asyncIngestService.getJob(jobId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Job not found: " + jobId));
    }

    @PostMapping("/ingest/srt")
    public IngestResult ingestSrt(@RequestBody IngestSrtRequest req) throws IOException {
        boolean polish = req.usePolish() == null || req.usePolish();
        TerminologyPolisher polisher = polish ? indexService.loadDefaultPolisher() : TerminologyPolisher.empty();
        String source = (req.subSource() == null || req.subSource().isBlank()) ? "bili_ai" : req.subSource();
        return indexService.ingestSrtText(
                req.bvid(),
                req.courseTitle(),
                req.partIndex() <= 0 ? 1 : req.partIndex(),
                req.videoTitle(),
                source,
                req.srtContent(),
                polisher,
                polish
        );
    }

    @PostMapping(value = "/ingest/srt-file", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public IngestResult ingestSrtFile(
            @RequestParam("bvid") String bvid,
            @RequestParam(value = "courseTitle", defaultValue = "B站课程") String courseTitle,
            @RequestParam(value = "partIndex", defaultValue = "1") int partIndex,
            @RequestParam(value = "videoTitle", defaultValue = "P1") String videoTitle,
            @RequestParam(value = "usePolish", defaultValue = "true") boolean usePolish,
            @RequestParam("file") MultipartFile file
    ) throws IOException {
        String srtContent = new String(file.getBytes(), StandardCharsets.UTF_8);
        TerminologyPolisher polisher = usePolish ? indexService.loadDefaultPolisher() : TerminologyPolisher.empty();
        return indexService.ingestSrtText(
                bvid, courseTitle, Math.max(1, partIndex), videoTitle, "bili_ai", srtContent, polisher, usePolish
        );
    }

    @GetMapping("/search")
    public List<SearchHit> search(
            @RequestParam("q") String query,
            @RequestParam(value = "topK", defaultValue = "5") int topK,
            @RequestParam(value = "bvid", required = false) String bvid
    ) {
        return indexService.search(query, topK, bvid);
    }

    @PostMapping("/qa")
    public StudyQaService.QaResponse qa(@RequestBody QaRequest req) {
        int k = req.topK() == null || req.topK() <= 0 ? 5 : req.topK();
        return qaService.answer(req.query(), req.bvid(), k);
    }

    @GetMapping("/qa/history")
    public List<StudyQaService.QaHistoryItem> qaHistory(
            @RequestParam(value = "bvid", defaultValue = "ALL") String bvid,
            @RequestParam(value = "limit", defaultValue = "20") int limit
    ) {
        return qaService.getHistory(bvid, limit);
    }

    @PostMapping("/syllabus/import")
    public List<SyllabusItem> importSyllabusText(@RequestBody SyllabusImportTextRequest req) {
        String source = (req.sourceFile() == null || req.sourceFile().isBlank()) ? "syllabus.md" : req.sourceFile();
        return syllabusAlignmentService.importTextSyllabus(req.bvid(), req.courseTitle(), source, req.content());
    }

    @PostMapping(value = "/syllabus/import-pdf", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public List<SyllabusItem> importSyllabusPdf(
            @RequestParam("bvid") String bvid,
            @RequestParam(value = "courseTitle", required = false) String courseTitle,
            @RequestParam("file") MultipartFile file
    ) throws IOException {
        String filename = file.getOriginalFilename() != null ? file.getOriginalFilename() : "syllabus.pdf";
        return syllabusAlignmentService.importPdfSyllabus(bvid, courseTitle, filename, file.getBytes());
    }

    @GetMapping("/syllabus/state")
    public SyllabusAlignmentService.SyllabusState getSyllabusState(@RequestParam("bvid") String bvid) {
        return syllabusAlignmentService.getCourseSyllabusState(bvid);
    }

    @PostMapping("/syllabus/align")
    public SyllabusAlignmentService.AlignmentReport alignSyllabus(@RequestBody AlignRequest req) {
        return syllabusAlignmentService.alignCourse(req.bvid());
    }

    @PostMapping("/prereq/trace")
    public SyllabusAlignmentService.PrereqTraceResult tracePrerequisites(@RequestBody PrereqTraceRequest req) {
        return syllabusAlignmentService.tracePrerequisites(req.bvid(), req.chunkId());
    }

    @DeleteMapping("/syllabus")
    public Map<String, Object> clearSyllabus(@RequestParam("bvid") String bvid) {
        syllabusAlignmentService.clearSyllabus(bvid);
        return Map.of("status", "cleared", "bvid", bvid);
    }

    @PostMapping("/glossary/generate")
    public Map<String, Object> generateGlossary(@RequestBody GlossaryGenerateRequest req) {
        glossaryGeneratorService.generateAndCache(
                req.bvid(),
                req.contextHints() == null ? List.of() : req.contextHints()
        );
        return Map.of("status", "ok", "bvid", req.bvid());
    }

    @PostMapping("/quiz/generate")
    public QuizAndMemoryService.QuizGenerationResult generateQuiz(@RequestBody QuizGenerateRequest req) {
        int count = req.count() == null || req.count() <= 0 ? 2 : req.count();
        return quizAndMemoryService.generateQuiz(req.bvid(), req.topic(), count);
    }

    @PostMapping("/quiz/grade")
    public QuizAndMemoryService.GradeResult gradeQuiz(@RequestBody QuizGradeRequest req) {
        return quizAndMemoryService.gradeAndRecord(
                req.bvid(), req.topic(), req.question(), req.expectedPoints(),
                req.userAnswer(), req.evidenceChunkId(), req.jumpUrl()
        );
    }

    @GetMapping("/weaknesses")
    public List<WeaknessRecord> listWeaknesses(
            @RequestParam("bvid") String bvid,
            @RequestParam(value = "status", defaultValue = "active") String status
    ) {
        return quizAndMemoryService.listWeaknesses(bvid, status);
    }

    @PostMapping("/weaknesses/{id}/resolve")
    public Map<String, Object> resolveWeakness(@PathVariable("id") long id) {
        boolean updated = quizAndMemoryService.markResolved(id);
        return Map.of("id", id, "resolved", updated);
    }
}
