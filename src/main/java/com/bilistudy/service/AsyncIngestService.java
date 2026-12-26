package com.bilistudy.service;

import com.bilistudy.ingest.PythonIngestWorker;
import com.bilistudy.ingest.TerminologyPolisher;
import com.bilistudy.model.IngestResult;
import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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
    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final ConcurrentHashMap<String, IngestJob> jobs = new ConcurrentHashMap<>();

    public AsyncIngestService(PythonIngestWorker worker, StudyIndexService indexService) {
        this.worker = worker;
        this.indexService = indexService;
    }

    public IngestJob submitBilibiliUrl(String url, String courseTitle, Path cookiesPath, Path subtitleDirOverride) {
        String bvid = extractBvid(url);
        if (bvid == null) {
            throw new IllegalArgumentException("无法从链接中识别有效的 B 站 BV 号: " + url);
        }
        String jobId = UUID.randomUUID().toString().substring(0, 8);
        Instant now = Instant.now();
        IngestJob initial = new IngestJob(jobId, bvid, url, JobState.PENDING, "任务已提交，等待调度", 0, now, now);
        jobs.put(jobId, initial);

        Path effectiveCookies = cookiesPath != null ? cookiesPath : resolveDefaultCookies();
        String effectiveTitle = (courseTitle == null || courseTitle.isBlank()) ? bvid : courseTitle;

        executor.submit(() -> runJob(jobId, bvid, url, effectiveTitle, effectiveCookies, subtitleDirOverride));
        return initial;
    }

    public Optional<IngestJob> getJob(String jobId) {
        return Optional.ofNullable(jobs.get(jobId));
    }

    public List<IngestJob> listJobs() {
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
            Path subtitleDirOverride
    ) {
        update(jobId, JobState.FETCHING, "正在调用 Python Worker 拉取课程元数据与字幕...", 0);
        try {
            Path targetOutDir = subtitleDirOverride != null
                    ? subtitleDirOverride.getParent()
                    : Path.of("data", "verify_" + bvid);
            PythonIngestWorker.WorkerResult workerRes = worker.fetchBilibiliMetadataAndSubs(
                    url, cookiesPath, targetOutDir, Duration.ofMinutes(4)
            );
            if (!workerRes.isSuccess()) {
                String tail = summarizeTail(workerRes.output(), 220);
                String errMsg = workerRes.timedOut()
                        ? "摄取超时"
                        : "Python Worker 执行失败 (exitCode=" + workerRes.exitCode() + ")" + (tail.isEmpty() ? "" : ": " + tail);
                update(jobId, JobState.FAILED, errMsg, 0);
                return;
            }

            update(jobId, JobState.INDEXING, "字幕拉取完成，正在解析纠偏并写入 SQLite 索引...", 0);
            List<Path> subtitleFiles = discoverSubtitleFiles(bvid, subtitleDirOverride);
            if (subtitleFiles.isEmpty()) {
                update(jobId, JobState.FAILED, "未找到可用的 .srt/.json 字幕文件（请检查本地 cookies.txt 是否有效）", 0);
                return;
            }

            TerminologyPolisher polisher = indexService.loadDefaultPolisher();
            int indexed = 0;
            for (Path sub : subtitleFiles) {
                int partIdx = extractPartIndex(sub.getFileName().toString(), indexed + 1);
                IngestResult res = indexService.ingestSubtitleFile(
                        bvid, courseTitle, partIdx, "P" + partIdx + " " + courseTitle, sub, polisher, true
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

    private void update(String jobId, JobState state, String msg, int indexedParts) {
        jobs.computeIfPresent(jobId, (k, old) -> old.withState(state, msg, indexedParts));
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
