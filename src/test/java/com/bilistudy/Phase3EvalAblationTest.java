package com.bilistudy;

import com.bilistudy.config.EmbeddingProperties;
import com.bilistudy.config.StudyProperties;
import com.bilistudy.eval.EvalRunner;
import com.bilistudy.eval.EvalSample;
import com.bilistudy.eval.HashingEmbeddingClient;
import com.bilistudy.ingest.TerminologyPolisher;
import com.bilistudy.model.IngestResult;
import com.bilistudy.retrieval.HybridRetrievalService;
import com.bilistudy.service.StudyIndexService;
import com.bilistudy.storage.SqliteStudyRepository;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class Phase3EvalAblationTest {

    @Test
    void testThreeWayAblationOnRealP1Subtitle(@TempDir Path tempDir) throws Exception {
        Path srtPath = Path.of("data/verify_BV1vcSczNEGb_cookie/subs/BV1vcSczNEGb_p1.ai-zh.srt");
        Path glossaryPath = Path.of("eval/glossary_sdd.json");
        Path samplesPath = Path.of("eval/samples/sdd_p1_samples.json");
        Assumptions.assumeTrue(Files.exists(srtPath), "Skipping real P1 ablation: local SRT not present");
        Assumptions.assumeTrue(Files.exists(samplesPath), "Skipping real P1 ablation: samples not present");

        List<EvalSample> samples = EvalRunner.loadSamples(samplesPath);
        assertThat(samples).hasSize(15);

        HashingEmbeddingClient embedder = new HashingEmbeddingClient(512);
        EmbeddingProperties embedProps = new EmbeddingProperties("local", "local", "local-hash-512", 10, 0.28, 60);

        // Baseline-1 & Baseline-2：无术语纠偏
        EvalRunner.EvalReport baseline1;
        EvalRunner.EvalReport baseline2;
        Path rawDb = tempDir.resolve("ablation_raw.db");
        try (SqliteStudyRepository repo = new SqliteStudyRepository(rawDb)) {
            StudyIndexService idx = new StudyIndexService(repo, new StudyProperties(rawDb.toString(), 45.0, 300.0, ""));
            IngestResult ing = idx.ingestSubtitleFile(
                    "BV1vcSczNEGb", "从 Vibe Coding 到 SDD", 1, "P1 Vibe Coding 与 SDD",
                    srtPath, TerminologyPolisher.empty(), false
            );
            HybridRetrievalService hybrid = new HybridRetrievalService(repo, embedder, embedProps);
            hybrid.indexVideoEmbeddings(ing.videoId(), false);

            baseline1 = EvalRunner.evaluate("Baseline-1 (Vector Only, No Polish)", samples, hybrid, HybridRetrievalService.Mode.VECTOR_ONLY);
            baseline2 = EvalRunner.evaluate("Baseline-2 (Hybrid RRF, No Polish)", samples, hybrid, HybridRetrievalService.Mode.HYBRID);
        }

        // MVP-Full：Hybrid RRF + 术语纠偏 + 父子时间片 + 引用校验
        EvalRunner.EvalReport mvpFull;
        Path fullDb = tempDir.resolve("ablation_full.db");
        try (SqliteStudyRepository repo = new SqliteStudyRepository(fullDb)) {
            StudyIndexService idx = new StudyIndexService(repo, new StudyProperties(fullDb.toString(), 45.0, 300.0, glossaryPath.toString()));
            TerminologyPolisher polisher = TerminologyPolisher.fromJson(glossaryPath);
            IngestResult ing = idx.ingestSubtitleFile(
                    "BV1vcSczNEGb", "从 Vibe Coding 到 SDD", 1, "P1 Vibe Coding 与 SDD",
                    srtPath, polisher, true
            );
            HybridRetrievalService hybrid = new HybridRetrievalService(repo, embedder, embedProps);
            hybrid.indexVideoEmbeddings(ing.videoId(), true);

            mvpFull = EvalRunner.evaluate("MVP-Full (Hybrid RRF + Polish + Validator)", samples, hybrid, HybridRetrievalService.Mode.HYBRID);
        }

        EvalRunner.writeAblationReports(List.of(baseline1, baseline2, mvpFull), Path.of("eval/runs"));

        // 核心验收指标断言
        assertThat(mvpFull.recallAt5()).isGreaterThanOrEqualTo(0.80);
        assertThat(mvpFull.terminologyRecallAt5()).isGreaterThan(baseline1.terminologyRecallAt5());
        assertThat(mvpFull.citationValidity()).isEqualTo(1.0);
        assertThat(mvpFull.refusalAccuracy()).isGreaterThanOrEqualTo(0.90);
        assertThat(Files.exists(Path.of("eval/runs/ablation-latest.csv"))).isTrue();
        assertThat(Files.exists(Path.of("eval/runs/ablation-latest.md"))).isTrue();
    }
}
