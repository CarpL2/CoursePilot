package com.bilistudy.service;

import com.bilistudy.agent.GlossaryGeneratorService;
import com.bilistudy.ingest.PythonIngestWorker;
import com.bilistudy.ingest.TerminologyPolisher;
import com.bilistudy.model.IngestResult;
import com.bilistudy.storage.StudyRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 异步 B 站课程摄取任务编排服务（有界线程池 + 状态机 PENDING -> FETCHING -> INDEXING -> DONE/FAILED）。
 */
@Service
public class AsyncIngestService {

    private static final Pattern BVID_PATTERN = Pattern.compile("(BV[0-9A-Za-z]{10})");
    private static final Pattern PART_PATTERN = Pattern.compile("_p(\\d+)\\.", Pattern.CASE_INSENSITIVE);

    public enum JobState {
        PENDING, FETCHING, INDEXING, DONE, FAILED
    }

    public record IngestJob(
            String jobId,
            String bvid,
            String url,
            JobState state,
            String message,
            int indexedParts,
            Instant createdAt,
            Instant updatedAt
    ) {
        public IngestJob withState(JobState nextState, String nextMessage, int parts) {
            return new IngestJob(jobId, bvid, url, nextState, nextMessage, parts, createdAt, Instant.now());
        }
    }

    private final PythonIngestWorker worker;
    private final StudyIndexService indexService;
    private final StudyRepository repository;
    private final GlossaryGeneratorService glossaryGeneratorService;
    private final ObjectMapper objectMapper;
    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final ConcurrentHashMap<String, IngestJob> jobs = new ConcurrentHashMap<>();

    @Autowired
    public AsyncIngestService(
            PythonIngestWorker worker,
            StudyIndexService indexService,
            StudyRepository repository,
            GlossaryGeneratorService glossaryGeneratorService,
            ObjectMapper objectMapper
    ) {
        this.worker = worker;
        this.indexService = indexService;
        this.repository = repository;
        this.glossaryGeneratorService = glossaryGeneratorService;
        this.objectMapper = objectMapper;
    }

    public AsyncIngestService(PythonIngestWorker worker, StudyIndexService indexService, StudyRepository repository) {
        this(worker, indexService, repository, null, new ObjectMapper());
    }

    public AsyncIngestService(PythonIngestWorker worker, StudyIndexService indexService) {
        this(worker, indexService, null, null, new ObjectMapper());
    }

    public IngestJob submitBilibiliUrl(String url, String courseTitle, Path cookiesPath, Path subtitleDirOverride) {
        return submitBilibiliUrl(url, courseTitle, cookiesPath, subtitleDirOverride, 1);
    }

    public IngestJob submitBilibiliUrl(
            String url,
            String courseTitle,
            Path cookiesPath,
            Path subtitleDirOverride,
            int maxParts
    ) {
        String bvid = extractBvid(url);
        if (bvid == null) {
            throw new IllegalArgumentException("无法从链接中识别有效的 B 站 BV 号: " + url);
        }
        String jobId = UUID.randomUUID().toString().substring(0, 8);
        Instant now = Instant.now();
        IngestJob initial = new IngestJob(jobId, bvid, url, JobState.PENDING, "任务已提交，等待调度", 0, now, now);
        jobs.put(jobId, initial);
        persistJob(initial);

        Path effectiveCookies = cookiesPath != null ? cookiesPath : resolveDefaultCookies();
        String effectiveTitle = (courseTitle == null || courseTitle.isBlank()) ? bvid : courseTitle;

        executor.submit(() -> runJob(jobId, bvid, url, effectiveTitle, effectiveCookies, subtitleDirOverride, maxParts));
        return initial;
    }

    public Optional<IngestJob> getJob(String jobId) {
        IngestJob mem = jobs.get(jobId);
        if (mem != null) {
            return Optional.of(mem);
        }
        if (repository == null) {
            return Optional.empty();
        }
        return repository.findIngestJob(jobId).map(AsyncIngestService::fromRecord);
    }

    public List<IngestJob> listJobs() {
        if (repository != null && jobs.isEmpty()) {
            return repository.listIngestJobs(30).stream().map(AsyncIngestService::fromRecord).toList();
        }
        return jobs.values().stream()
                .sorted(Comparator.comparing(IngestJob::createdAt).reversed())
                .toList();
    }

    private void runJob(
            String jobId,
            String bvid,
            String url,
            String courseTitle,
            Path cookiesPath,
            Path subtitleDirOverride,
            int maxParts
    ) {
        update(jobId, JobState.FETCHING, "正在调用 Python Worker 拉取课程元数据与字幕...", 0);
        try {
            Path targetOutDir = subtitleDirOverride != null
                    ? subtitleDirOverride.getParent()
                    : Path.of("data", "verify_" + bvid);
            PythonIngestWorker.WorkerResult workerRes = (maxParts == 1)
                    ? worker.fetchBilibiliMetadataAndSubs(url, cookiesPath, targetOutDir, Duration.ofMinutes(6))
                    : worker.fetchBilibiliMetadataAndSubs(url, cookiesPath, targetOutDir, maxParts, Duration.ofMinutes(6));
            if (!workerRes.isSuccess()) {
                String tail = summarizeTail(workerRes.output(), 220);
                String errMsg = workerRes.timedOut()
                        ? "摄取超时"
                        : "Python Worker 执行失败 (exitCode=" + workerRes.exitCode() + ")" + (tail.isEmpty() ? "" : ": " + tail);
                update(jobId, JobState.FAILED, errMsg, 0);
                return;
            }

            update(jobId, JobState.INDEXING, "元数据拉取完成，正在检查字幕并构建索引...", 0);
            List<Path> subtitleFiles = discoverSubtitleFiles(bvid, subtitleDirOverride);
            if (subtitleFiles.isEmpty()) {
                update(jobId, JobState.FETCHING, "未检测到 B 站 AI 字幕，正在自动降级调用本地 Whisper 转写音频...", 0);
                PythonIngestWorker.WorkerResult whisperRes = worker.transcribeWithWhisperFallback(
                        url, cookiesPath, targetOutDir, Duration.ofMinutes(10)
                );
                if (whisperRes.isSuccess()) {
                    subtitleFiles = discoverSubtitleFiles(bvid, subtitleDirOverride);
                }
                if (subtitleFiles.isEmpty()) {
                    String tail = summarizeTail(whisperRes.output(), 180);
                    update(jobId, JobState.FAILED,
                            "未找到可用 AI 字幕且 Whisper 降级失败" + (tail.isEmpty() ? "" : ": " + tail), 0);
                    return;
                }
            }

            CourseMetaInfo meta = loadMetadataIfPresent(targetOutDir);
            String resolvedCourseTitle = (courseTitle == null || courseTitle.isBlank() || courseTitle.equals(bvid))
                    && !meta.courseTitle().isBlank()
                    ? meta.courseTitle()
                    : courseTitle;

            TerminologyPolisher polisher = resolveCoursePolisher(bvid, resolvedCourseTitle, meta.partTitles());
            int indexed = 0;
            for (Path sub : subtitleFiles) {
                int partIdx = extractPartIndex(sub.getFileName().toString(), indexed + 1);
                String partTitle = meta.partTitles().getOrDefault(partIdx, "P" + partIdx + " " + resolvedCourseTitle);
                IngestResult res = indexService.ingestSubtitleFile(
                        bvid, resolvedCourseTitle, partIdx, partTitle, sub, polisher, true
                );
                if (res.childCount() > 0) {
                    indexed++;
                }
            }
            update(jobId, JobState.DONE, "已完成入库与索引，共索引 " + indexed + " 个分 P", indexed);
        } catch (Exception e) {
            update(jobId, JobState.FAILED, "异步入库异常: " + e.getMessage(), 0);
        }
    }

    private record CourseMetaInfo(String courseTitle, Map<Integer, String> partTitles) {
    }

    CourseMetaInfo loadMetadataIfPresent(Path outDir) {
        if (outDir == null) {
            return new CourseMetaInfo("", Map.of());
        }
        Path metaFile = outDir.resolve("metadata.json");
        if (!Files.exists(metaFile)) {
            return new CourseMetaInfo("", Map.of());
        }
        try {
            JsonNode root = objectMapper.readTree(metaFile.toFile());
            String title = root.path("title").asText("").trim();
            Map<Integer, String> partTitles = new LinkedHashMap<>();
            JsonNode entries = root.path("entries");
            if (entries.isArray() && !entries.isEmpty()) {
                int idx = 1;
                for (JsonNode entry : entries) {
                    String pt = entry.path("title").asText("").trim();
                    if (!pt.isEmpty()) {
                        partTitles.put(idx, pt);
                    }
                    idx++;
                }
            } else if (!title.isEmpty()) {
                partTitles.put(1, title);
            }
            return new CourseMetaInfo(title, partTitles);
        } catch (Exception e) {
            return new CourseMetaInfo("", Map.of());
        }
    }

    private TerminologyPolisher resolveCoursePolisher(
            String bvid,
            String courseTitle,
            Map<Integer, String> partTitles
    ) throws IOException {
        if (glossaryGeneratorService != null) {
            if (repository != null) {
                Optional<Long> existingId = repository.findCourseIdByBvid(bvid);
                if (existingId.isPresent() && repository.loadCourseGlossary(existingId.get()).isPresent()) {
                    return glossaryGeneratorService.loadCached(existingId.get());
                }
            }
            List<String> hints = new ArrayList<>();
            hints.add("课程标题：" + courseTitle);
            partTitles.entrySet().stream()
                    .limit(12)
                    .forEach(e -> hints.add("P" + e.getKey() + "：" + e.getValue()));
            TerminologyPolisher generated = glossaryGeneratorService.generateAndCache(bvid, hints);
            if (!generated.isEmpty()) {
                return generated;
            }
        }
        return indexService.loadDefaultPolisher();
    }

    private void update(String jobId, JobState state, String msg, int indexedParts) {
        IngestJob updated = jobs.computeIfPresent(jobId, (k, old) -> old.withState(state, msg, indexedParts));
        if (updated != null) {
            persistJob(updated);
        }
    }

    private void persistJob(IngestJob job) {
        if (repository == null) {
            return;
        }
        repository.upsertIngestJob(new StudyRepository.IngestJobRecord(
                job.jobId(),
                job.bvid(),
                job.url(),
                job.state().name(),
                job.message(),
                job.indexedParts(),
                job.createdAt().toString(),
                job.updatedAt().toString()
        ));
    }

    private static IngestJob fromRecord(StudyRepository.IngestJobRecord r) {
        return new IngestJob(
                r.jobId(),
                r.bvid(),
                r.url(),
                JobState.valueOf(r.state()),
                r.message(),
                r.indexedParts(),
                Instant.parse(r.createdAt()),
                Instant.parse(r.updatedAt())
        );
    }

    private List<Path> discoverSubtitleFiles(String bvid, Path overrideDir) throws IOException {
        List<Path> candidates = new ArrayList<>();
        if (overrideDir != null) {
            candidates.add(overrideDir);
        } else {
            candidates.add(Path.of("data", "verify_" + bvid + "_cookie", "subs"));
            candidates.add(Path.of("data", "verify_" + bvid, "subs"));
        }

        for (Path dir : candidates) {
            if (Files.isDirectory(dir)) {
                try (Stream<Path> stream = Files.list(dir)) {
                    List<Path> found = stream
                            .filter(Files::isRegularFile)
                            .filter(p -> {
                                String n = p.getFileName().toString().toLowerCase();
                                return n.endsWith(".srt") || n.endsWith(".json");
                            })
                            .sorted()
                            .toList();
                    if (!found.isEmpty()) {
                        return found;
                    }
                }
            }
        }
        return List.of();
    }

    public static String extractBvid(String urlOrBvid) {
        if (urlOrBvid == null) {
            return null;
        }
        Matcher m = BVID_PATTERN.matcher(urlOrBvid);
        return m.find() ? m.group(1) : null;
    }

    static int extractPartIndex(String filename, int fallback) {
        Matcher m = PART_PATTERN.matcher(filename);
        if (m.find()) {
            return Math.max(1, Integer.parseInt(m.group(1)));
        }
        return fallback;
    }

    private static Path resolveDefaultCookies() {
        Path p1 = Path.of("www.bilibili.com_cookies.txt");
        if (Files.exists(p1)) {
            return p1;
        }
        Path p2 = Path.of("cookies.txt");
        return Files.exists(p2) ? p2 : null;
    }

    private static String summarizeTail(String output, int maxChars) {
        if (output == null || output.isBlank()) {
            return "";
        }
        String trimmed = output.trim();
        return trimmed.length() <= maxChars ? trimmed : "..." + trimmed.substring(trimmed.length() - maxChars);
    }

    @PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }
}
