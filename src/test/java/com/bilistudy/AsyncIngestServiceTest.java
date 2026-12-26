package com.bilistudy;

import com.bilistudy.config.StudyProperties;
import com.bilistudy.ingest.PythonIngestWorker;
import com.bilistudy.service.AsyncIngestService;
import com.bilistudy.service.StudyIndexService;
import com.bilistudy.storage.SqliteStudyRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class AsyncIngestServiceTest {

    @Test
    void testExtractBvid() {
        assertThat(AsyncIngestService.extractBvid("https://www.bilibili.com/video/BV1vcSczNEGb/?p=1"))
                .isEqualTo("BV1vcSczNEGb");
        assertThat(AsyncIngestService.extractBvid("invalid-url")).isNull();
    }

    @Test
    void testAsyncJobTransitionsToDoneAndIndexesSubtitles(@TempDir Path tempDir) throws Exception {
        Path dbPath = tempDir.resolve("async.db");
        Path subsDir = tempDir.resolve("subs");
        Files.createDirectories(subsDir);
        Files.writeString(
                subsDir.resolve("BV1ASYNCTEST_p1.ai-zh.srt"),
                "1\n00:00:05,000 --> 00:00:25,000\n本节讲解 Java 异步线程池编排与状态机\n",
                StandardCharsets.UTF_8
        );

        PythonIngestWorker stubWorker = new PythonIngestWorker() {
            @Override
            public WorkerResult fetchBilibiliMetadataAndSubs(String url, Path cookiesPath, Path outDir, Duration timeout) {
                return new WorkerResult(0, "ok", false);
            }
        };

        try (SqliteStudyRepository repo = new SqliteStudyRepository(dbPath)) {
            StudyIndexService indexService = new StudyIndexService(repo, new StudyProperties(dbPath.toString(), 45.0, 300.0, ""));
            AsyncIngestService asyncService = new AsyncIngestService(stubWorker, indexService);
            try {
                AsyncIngestService.IngestJob job = asyncService.submitBilibiliUrl(
                        "https://www.bilibili.com/video/BV1ASYNCTEST/", "异步编排课程", null, subsDir
                );

                // 等待后台线程完成（最多 5 秒）
                AsyncIngestService.IngestJob current = job;
                long deadline = System.currentTimeMillis() + 5000;
                while (System.currentTimeMillis() < deadline
                        && current.state() != AsyncIngestService.JobState.DONE
                        && current.state() != AsyncIngestService.JobState.FAILED) {
                    Thread.sleep(50);
                    current = asyncService.getJob(job.jobId()).orElseThrow();
                }

                assertThat(current.state()).isEqualTo(AsyncIngestService.JobState.DONE);
                assertThat(current.indexedParts()).isEqualTo(1);
                assertThat(repo.listCourses()).hasSize(1);
                assertThat(repo.listCourses().get(0).bvid()).isEqualTo("BV1ASYNCTEST");
                assertThat(repo.searchBm25("异步线程池", 3, "BV1ASYNCTEST")).hasSize(1);
            } finally {
                asyncService.shutdown();
            }
        }
    }

    @Test
    void testAsyncJobTransitionsToFailedOnWorkerError(@TempDir Path tempDir) throws Exception {
        Path dbPath = tempDir.resolve("async_fail.db");
        PythonIngestWorker failingWorker = new PythonIngestWorker() {
            @Override
            public WorkerResult fetchBilibiliMetadataAndSubs(String url, Path cookiesPath, Path outDir, Duration timeout) {
                return new WorkerResult(1, "network error", false);
            }
        };

        try (SqliteStudyRepository repo = new SqliteStudyRepository(dbPath)) {
            StudyIndexService indexService = new StudyIndexService(repo, new StudyProperties(dbPath.toString(), 45.0, 300.0, ""));
            AsyncIngestService asyncService = new AsyncIngestService(failingWorker, indexService);
            try {
                AsyncIngestService.IngestJob job = asyncService.submitBilibiliUrl(
                        "https://www.bilibili.com/video/BV1FAIL12345/", "失败测试", null, tempDir
                );
                AsyncIngestService.IngestJob current = job;
                long deadline = System.currentTimeMillis() + 5000;
                while (System.currentTimeMillis() < deadline
                        && current.state() != AsyncIngestService.JobState.DONE
                        && current.state() != AsyncIngestService.JobState.FAILED) {
                    Thread.sleep(50);
                    current = asyncService.getJob(job.jobId()).orElseThrow();
                }
                assertThat(current.state()).isEqualTo(AsyncIngestService.JobState.FAILED);
                assertThat(current.message()).contains("exitCode=1");
            } finally {
                asyncService.shutdown();
            }
        }
    }
}
