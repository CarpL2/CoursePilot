package com.bilistudy;

import com.bilistudy.agent.StudyQaService;
import com.bilistudy.config.LlmProperties;
import com.bilistudy.config.StudyProperties;
import com.bilistudy.eval.BenchCompare;
import com.bilistudy.eval.EvalRunner;
import com.bilistudy.ingest.TerminologyPolisher;
import com.bilistudy.model.SyllabusItem;
import com.bilistudy.runtime.FakeLlmClient;
import com.bilistudy.service.StudyIndexService;
import com.bilistudy.storage.SqliteStudyRepository;
import com.bilistudy.storage.StudyRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MultiCourseAndBenchCompareTest {

    @Test
    void testSafeCascadeDeleteClearsFts5AndAllChildTables(@TempDir Path tempDir) {
        Path dbPath = tempDir.resolve("lifecycle.db");
        StudyProperties studyProps = new StudyProperties(dbPath.toString(), 45.0, 300.0, "");
        LlmProperties llmProps = new LlmProperties("deepseek", "https://api.deepseek.com/v1", "sk-test", "deepseek-chat", 15, 0, 8000);

        try (SqliteStudyRepository repo = new SqliteStudyRepository(dbPath)) {
            StudyIndexService indexService = new StudyIndexService(repo, studyProps);
            indexService.ingestSrtText("BV1DEL", "待删除的操作系统课", 1, "P1 死锁", "bili_ai", """
                    1
                    00:00:05,000 --> 00:00:30,000
                    死锁四个必要条件包括互斥、占有且等待、不可剥夺和循环等待。
                    """, TerminologyPolisher.empty(), true);
            indexService.ingestSrtText("BV1KEEP", "保留的计网课", 1, "P1 TCP", "bili_ai", """
                    1
                    00:00:05,000 --> 00:00:30,000
                    TCP 三次握手用于建立可靠连接。
                    """, TerminologyPolisher.empty(), true);

            long delId = repo.findCourseIdByBvid("BV1DEL").orElseThrow();
            repo.updateCourseExamDate("BV1DEL", "2027-01-10");
            repo.updateCourseExamDate("BV1KEEP", "2027-01-18");
            repo.replaceSyllabusItems(delId, "os.md", List.of(
                    new SyllabusItem(0L, delId, "os.md", "p.1", "死锁", "四个条件")
            ));
            repo.recordWeakness(delId, "死锁", "简述死锁四条件", "漏写了循环等待", "互斥/占有且等待/不可剥夺/循环等待", null, "");
            repo.upsertIngestJob(new StudyRepository.IngestJobRecord(
                    "job123", "BV1DEL", "https://www.bilibili.com/video/BV1DEL", "DONE", "ok", 1,
                    "2026-12-27T00:00:00Z", "2026-12-27T00:01:00Z"
            ));

            FakeLlmClient fakeLlm = new FakeLlmClient();
            StudyQaService qaService = new StudyQaService(repo, fakeLlm, llmProps);
            fakeLlm.enqueueText("死锁需要四个必要条件 [E1]。");
            qaService.answer("死锁四个必要条件", "BV1DEL", 3);

            assertThat(repo.searchBm25("死锁", 5, null)).isNotEmpty();
            assertThat(qaService.getHistory("BV1DEL", 10)).hasSize(1);
            assertThat(repo.listAllActiveWeaknesses(10)).hasSize(1);
            assertThat(repo.findIngestJob("job123")).isPresent();

            // 事务级安全级联删除 BV1DEL
            boolean deleted = repo.deleteCourse("BV1DEL");
            assertThat(deleted).isTrue();
            assertThat(repo.findCourseIdByBvid("BV1DEL")).isEmpty();
            // 核心不变量：FTS5 必须被显式清理，不能留下幽灵检索命中！
            assertThat(repo.searchBm25("死锁", 5, null)).isEmpty();
            assertThat(repo.listAllActiveWeaknesses(10)).isEmpty();
            assertThat(qaService.getHistory("BV1DEL", 10)).isEmpty();
            assertThat(repo.findIngestJob("job123")).isEmpty();

            // 保留的课程不受影响，且 examDate 保留
            List<StudyRepository.CourseSummary> remaining = repo.listCourses();
            assertThat(remaining).hasSize(1);
            assertThat(remaining.get(0).bvid()).isEqualTo("BV1KEEP");
            assertThat(remaining.get(0).examDate()).isEqualTo("2027-01-18");
            assertThat(repo.searchBm25("TCP 三次握手", 5, null)).isNotEmpty();
        }
    }

    @Test
    void testBenchCompareCsvDetectsImprovementAndRegression(@TempDir Path tempDir) throws Exception {
        Path baseDir = tempDir.resolve("base");
        Path candDir = tempDir.resolve("cand");

        EvalRunner.writeAblationReports(List.of(
                new EvalRunner.EvalReport("MVP-Full", 15, 1.0, 1.0, 0.75, 1.0, 1.0, 2.0),
                new EvalRunner.EvalReport("BM25-Raw", 15, 0.80, 0.40, 0.60, 1.0, 1.0, 1.2)
        ), baseDir);

        EvalRunner.writeAblationReports(List.of(
                new EvalRunner.EvalReport("MVP-Full", 15, 1.0, 1.0, 0.875, 1.0, 1.0, 1.8),
                new EvalRunner.EvalReport("BM25-Raw", 15, 0.70, 0.40, 0.60, 1.0, 0.85, 1.5)
        ), candDir);

        BenchCompare.ComparisonSummary summary = BenchCompare.compareCsv(
                baseDir.resolve("ablation-latest.csv"),
                candDir.resolve("ablation-latest.csv")
        );

        assertThat(summary.hasAnyRegression()).isTrue();
        assertThat(summary.rows()).hasSize(2);

        BenchCompare.ComparisonRow mvpRow = summary.rows().get(0);
        assertThat(mvpRow.regressed()).isFalse();
        assertThat(mvpRow.deltaTimestampAccuracy()).isEqualTo(0.125);

        BenchCompare.ComparisonRow rawRow = summary.rows().get(1);
        assertThat(rawRow.regressed()).isTrue();
        assertThat(rawRow.regressionReasons()).anyMatch(r -> r.contains("Recall@5"));
        assertThat(rawRow.regressionReasons()).anyMatch(r -> r.contains("Refusal Acc"));

        String md = BenchCompare.formatMarkdown(summary);
        assertThat(md).contains("BenchCompare").contains("MVP-Full").contains("REGRESSED");
    }
}
