package com.bilistudy;

import com.bilistudy.config.EmbeddingProperties;
import com.bilistudy.config.StudyProperties;
import com.bilistudy.ingest.TerminologyPolisher;
import com.bilistudy.model.IngestResult;
import com.bilistudy.retrieval.EmbeddingClient;
import com.bilistudy.retrieval.FloatVectorCodec;
import com.bilistudy.retrieval.HybridRetrievalService;
import com.bilistudy.storage.SqliteStudyRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class HybridRetrievalTest {

    private static final String SAMPLE_SRT = """
            1
            00:00:10,000 --> 00:00:30,000
            本节介绍 SDD 规范驱动编程，强调先写文档规范再让 AI 编写代码。

            2
            00:01:00,000 --> 00:01:30,000
            数据库崩溃恢复依赖 WAL 预写日志和检查点机制来保证持久性。
            """;

    @Test
    void testFloatVectorCodecRoundtripAndCosineSimilarity() {
        float[] v1 = new float[]{1.0f, 0.0f, 0.5f};
        byte[] bytes = FloatVectorCodec.toBytes(v1);
        float[] decoded = FloatVectorCodec.fromBytes(bytes);

        assertThat(decoded).containsExactly(1.0f, 0.0f, 0.5f);
        assertThat(FloatVectorCodec.cosineSimilarity(v1, decoded)).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-6));
        assertThat(FloatVectorCodec.cosineSimilarity(new float[]{1f, 0f}, new float[]{0f, 1f})).isEqualTo(0.0);
    }

    @Test
    void testHybridRrfFusionAndSemanticRecallAndFallback(@TempDir Path tempDir) {
        Path dbPath = tempDir.resolve("hybrid.db");
        StudyProperties studyProps = new StudyProperties(dbPath.toString(), 45.0, 300.0, "");
        EmbeddingProperties embedProps = new EmbeddingProperties("http://fake", "sk-fake", "fake-bge", 10, 0.25, 60);

        // 构造一个模拟语义编码器：把“断电不丢数据”映射到与“WAL 预写日志/持久性”同方向，测试纯词法搜不到但语义路能召回
        EmbeddingClient stubEmbedder = new EmbeddingClient() {
            @Override
            public String modelName() {
                return "fake-bge";
            }

            @Override
            public boolean isConfigured() {
                return true;
            }

            @Override
            public List<float[]> embed(List<String> texts) {
                return texts.stream().map(this::encode).toList();
            }

            private float[] encode(String t) {
                if (t.contains("WAL") || t.contains("持久") || t.contains("宕机防丢失")) {
                    return new float[]{0.0f, 1.0f, 0.1f};
                }
                if (t.contains("SDD") || t.contains("规范")) {
                    return new float[]{1.0f, 0.0f, 0.1f};
                }
                return new float[]{0.0f, 0.0f, 1.0f};
            }
        };

        try (SqliteStudyRepository repo = new SqliteStudyRepository(dbPath)) {
            com.bilistudy.service.StudyIndexService indexService = new com.bilistudy.service.StudyIndexService(repo, studyProps);
            IngestResult ingested = indexService.ingestSrtText(
                    "BV1HYB", "系统设计", 1, "P1", "bili_ai",
                    SAMPLE_SRT, TerminologyPolisher.empty(), true
            );

            HybridRetrievalService hybrid = new HybridRetrievalService(repo, stubEmbedder, embedProps);
            int embedded = hybrid.indexVideoEmbeddings(ingested.videoId(), true);
            assertThat(embedded).isEqualTo(2);

            // 1. 纯 BM25 查“宕机防丢失”命中 0 条，但 Hybrid 通过语义路精准命中 WAL 片段（60s）
            assertThat(repo.searchBm25("宕机防丢失", 3, "BV1HYB")).isEmpty();
            HybridRetrievalService.RetrievalResult semRes = hybrid.search("宕机防丢失", 3, "BV1HYB", HybridRetrievalService.Mode.HYBRID);
            assertThat(semRes.degraded()).isFalse();
            assertThat(semRes.modeUsed()).isEqualTo("hybrid_rrf");
            assertThat(semRes.hits()).hasSize(1);
            assertThat(semRes.hits().get(0).startSec()).isEqualTo(60.0);

            // 2. 模拟 Embedding 服务故障 -> 自动降级纯 BM25 并标记 degraded=true
            EmbeddingClient brokenEmbedder = new EmbeddingClient() {
                @Override
                public String modelName() {
                    return "broken";
                }

                @Override
                public boolean isConfigured() {
                    return true;
                }

                @Override
                public List<float[]> embed(List<String> texts) {
                    throw new EmbeddingException("simulated 503 outage");
                }
            };
            HybridRetrievalService degradedService = new HybridRetrievalService(repo, brokenEmbedder, embedProps);
            HybridRetrievalService.RetrievalResult fallbackRes = degradedService.search("SDD 规范", 3, "BV1HYB");
            assertThat(fallbackRes.degraded()).isTrue();
            assertThat(fallbackRes.modeUsed()).isEqualTo("bm25_fallback");
            assertThat(fallbackRes.hits()).isNotEmpty();
            assertThat(fallbackRes.hits().get(0).startSec()).isEqualTo(10.0);
        }
    }
}
