package com.bilistudy;

import com.bilistudy.config.StudyProperties;
import com.bilistudy.ingest.ParentChildChunker;
import com.bilistudy.ingest.SrtParser;
import com.bilistudy.ingest.TerminologyPolisher;
import com.bilistudy.model.IngestResult;
import com.bilistudy.model.SearchHit;
import com.bilistudy.model.SubtitleSegment;
import com.bilistudy.service.StudyIndexService;
import com.bilistudy.storage.FtsTokenizer;
import com.bilistudy.storage.SqliteStudyRepository;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class Phase1CoreTest {

    private static final String SAMPLE_SRT = """
            1
            00:00:00,080 --> 00:00:05,560
            大家好，今天讲 SDD 规范驱动编程

            2
            00:00:25,630 --> 00:00:33,800
            很多同学每天都在使用 web coding，但是采用 SDD 的外部coding 很少

            3
            00:01:10,000 --> 00:01:25,000
            接下来我们看 Redis 的 RDB 和 AOF 持久化机制
            """;

    @Test
    void testParseSrtText() {
        List<SubtitleSegment> segs = SrtParser.parseSrtText(SAMPLE_SRT);
        assertThat(segs).hasSize(3);
        assertThat(segs.get(0).startSec()).isEqualTo(0.08);
        assertThat(segs.get(0).endSec()).isEqualTo(5.56);
        assertThat(segs.get(0).text()).contains("SDD");
        assertThat(segs.get(2).startSec()).isEqualTo(70.0);
    }

    @Test
    void testTerminologyPolisherPreservesRawAndCounts() {
        TerminologyPolisher polisher = new TerminologyPolisher(
                Map.of("Vibe Coding", List.of("web coding", "外部coding"))
        );
        String raw = "每天都在使用 web coding，采用外部coding 很少";
        TerminologyPolisher.PolishResult res = polisher.polish(raw);

        assertThat(raw).isEqualTo("每天都在使用 web coding，采用外部coding 很少");
        assertThat(res.polishedText()).isEqualTo("每天都在使用 Vibe Coding，采用Vibe Coding 很少");
        assertThat(res.replacements()).containsEntry("Vibe Coding", 2);
    }

    @Test
    void testFtsTokenizerMixedZhEn() {
        List<String> tokens = Arrays.asList(FtsTokenizer.tokenize("Vibe Coding 与 规范驱动编程 C++").split("\\s+"));
        assertThat(tokens).contains("vibe", "coding", "c++", "规范", "驱动");
    }

    @Test
    void testParentChildAndBm25Ablation(@TempDir Path tempDir) {
        List<SubtitleSegment> segs = SrtParser.parseSrtText(SAMPLE_SRT);
        Path dbPath = tempDir.resolve("test.db");

        ParentChildChunker.ChunkBundle rawBundle = ParentChildChunker.build(
                segs, TerminologyPolisher.empty(), 30.0, 120.0
        );

        try (SqliteStudyRepository repo = new SqliteStudyRepository(dbPath)) {
            long cid = repo.upsertCourse("BV1TEST", "SDD 课程", 85.0);
            long vid = repo.upsertVideo(cid, 1, "P1 介绍", 85.0, "bili_ai");
            repo.replaceVideoChunks(vid, rawBundle.parents(), rawBundle.children(), false);

            // 1. 不开术语纠偏：查 "Vibe" 为空；查 "Vibe Coding" 只能沾边命中 "coding"
            assertThat(repo.searchBm25("Vibe", 3, null)).isEmpty();
            List<SearchHit> hitsBefore = repo.searchBm25("Vibe Coding", 3, null);
            assertThat(hitsBefore).hasSize(1);
            assertThat(hitsBefore.get(0).matchedTerms()).containsExactly("coding");

            // 2. 开启术语纠偏并幂等重导：不产生重复行，精准命中并保留 rawText
            TerminologyPolisher polisher = new TerminologyPolisher(
                    Map.of("Vibe Coding", List.of("web coding", "外部coding"))
            );
            ParentChildChunker.ChunkBundle polishedBundle = ParentChildChunker.build(
                    segs, polisher, 30.0, 120.0
            );
            assertThat(polishedBundle.totalPolishCounts()).containsEntry("Vibe Coding", 2);
            repo.replaceVideoChunks(vid, polishedBundle.parents(), polishedBundle.children(), true);

            assertThat(repo.countChunks()).isEqualTo(
                    polishedBundle.parents().size() + polishedBundle.children().size()
            );

            List<SearchHit> hitsAfter = repo.searchBm25("Vibe Coding", 3, null);
            assertThat(hitsAfter).hasSize(1);
            SearchHit hit = hitsAfter.get(0);
            assertThat(hit.bvid()).isEqualTo("BV1TEST");
            assertThat(hit.partIndex()).isEqualTo(1);
            assertThat(hit.startSec()).isEqualTo(25.63);
            assertThat(hit.jumpUrl()).isEqualTo("https://www.bilibili.com/video/BV1TEST?p=1&t=25");
            assertThat(hit.childRawText()).contains("web coding");
            assertThat(hit.childText()).contains("Vibe Coding");
            assertThat(hit.parentText()).contains("Redis");
            assertThat(hit.matchedTerms()).containsExactly("vibe", "coding");

            // 3. 中文专有名词检索
            List<SearchHit> hitsRedis = repo.searchBm25("持久化机制", 3, null);
            assertThat(hitsRedis).hasSize(1);
            assertThat(hitsRedis.get(0).startSec()).isEqualTo(70.0);

            // 4. 全链路 agent_traces 已记录（前 2 次 + 后 2 次 = 4 条）
            assertThat(repo.countTraces()).isEqualTo(4L);
        }
    }

    @Test
    void testRealP1SubtitleEndToEndAcceptance(@TempDir Path tempDir) throws Exception {
        Path srtPath = Path.of("data/verify_BV1vcSczNEGb_cookie/subs/BV1vcSczNEGb_p1.ai-zh.srt");
        Path glossaryPath = Path.of("eval/glossary_sdd.json");
        Assumptions.assumeTrue(Files.exists(srtPath), "Skipping real P1 test: local SRT not present");
        Assumptions.assumeTrue(Files.exists(glossaryPath), "Skipping real P1 test: glossary not present");

        StudyProperties props = new StudyProperties(
                tempDir.resolve("p1_ablation.db").toString(), 45.0, 300.0, glossaryPath.toString()
        );
        TerminologyPolisher polisher = TerminologyPolisher.fromJson(glossaryPath);

        try (SqliteStudyRepository repo = new SqliteStudyRepository(Path.of(props.dbPath()))) {
            StudyIndexService service = new StudyIndexService(repo, props);

            // Baseline（无术语纠偏）
            IngestResult rawRes = service.ingestSubtitleFile(
                    "BV1vcSczNEGb", "从Vibe Coding到SDD", 1, "P1 Vibe Coding与SDD",
                    srtPath, TerminologyPolisher.empty(), false
            );
            assertThat(rawRes.rawSegmentCount()).isEqualTo(322);
            assertThat(rawRes.parentCount()).isEqualTo(3);
            assertThat(rawRes.childCount()).isEqualTo(17);
            assertThat(service.search("Vibe", 3, "BV1vcSczNEGb")).isEmpty();

            // Polished（开启术语纠偏）
            IngestResult polishedRes = service.ingestSubtitleFile(
                    "BV1vcSczNEGb", "从Vibe Coding到SDD", 1, "P1 Vibe Coding与SDD",
                    srtPath, polisher, true
            );
            assertThat(polishedRes.polishReplacements()).containsEntry("Vibe Coding", 39);

            List<SearchHit> vibeHits = service.search("Vibe", 3, "BV1vcSczNEGb");
            assertThat(vibeHits).hasSize(3);
            assertThat(vibeHits.get(0).jumpUrl()).startsWith("https://www.bilibili.com/video/BV1vcSczNEGb?p=1&t=");
            assertThat(vibeHits.get(0).childText()).contains("Vibe Coding");

            List<SearchHit> sddHits = service.search("规范驱动编程", 2, "BV1vcSczNEGb");
            assertThat(sddHits).hasSize(2);
            assertThat(sddHits.get(0).score()).isGreaterThan(5.0);
        }
    }
}
