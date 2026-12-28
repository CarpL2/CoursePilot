package com.bilistudy.retrieval;

import com.bilistudy.config.EmbeddingProperties;
import com.bilistudy.model.SearchHit;
import com.bilistudy.storage.StudyRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 混合检索服务（SQLite FTS5 BM25 + Float32 内存余弦向量 + RRF 融合 + 自动降级）。
 * 可靠性不变量：Embedding 未配置或调用失败时，自动降级为纯 BM25 并在结果与 Trace 中标记 degraded=true。
 */
@Service
public class HybridRetrievalService {

    public enum Mode {
        HYBRID,
        VECTOR_ONLY,
        BM25_ONLY
    }

    public record RetrievalResult(
            List<SearchHit> hits,
            boolean degraded,
            String modeUsed,
            double latencyMs
    ) {
    }

    private final StudyRepository repository;
    private final EmbeddingClient embeddingClient;
    private final EmbeddingProperties properties;

    public HybridRetrievalService(
            StudyRepository repository,
            EmbeddingClient embeddingClient,
            EmbeddingProperties properties
    ) {
        this.repository = repository;
        this.embeddingClient = embeddingClient;
        this.properties = properties;
    }

    /**
     * 为指定分 P 的所有 Child Chunk 生成并持久化向量。
     * @param usePolished true 使用纠偏后文本（默认）；false 使用 rawText（用于消融实验 Baseline-1/2）。
     */
    public int indexVideoEmbeddings(long videoId, boolean usePolished) {
        if (!embeddingClient.isConfigured()) {
            return 0;
        }
        List<StudyRepository.ChildChunkRecord> children = repository.listChildChunksForVideo(videoId);
        if (children.isEmpty()) {
            return 0;
        }
        List<String> texts = children.stream()
                .map(c -> usePolished ? c.polishedText() : c.rawText())
                .toList();
        List<float[]> vectors = embeddingClient.embed(texts);
        int count = Math.min(children.size(), vectors.size());
        for (int i = 0; i < count; i++) {
            repository.saveChunkEmbedding(children.get(i).chunkId(), embeddingClient.modelName(), vectors.get(i));
        }
        return count;
    }

    public RetrievalResult search(String query, int topK, String bvid) {
        return search(query, topK, bvid, Mode.HYBRID);
    }

    /**
     * 仅检索早于指定分 P 的课程内容（partIndex < beforePartIndex），用于“前置概念追溯”。
     */
    public RetrievalResult searchBeforePart(String query, int topK, String bvid, int beforePartIndex) {
        if (beforePartIndex <= 1) {
            return new RetrievalResult(List.of(), false, "no_prior_part", 0.0);
        }
        int fetchK = Math.max(topK * 4, 12);
        RetrievalResult raw = search(query, fetchK, bvid, Mode.HYBRID);
        List<SearchHit> filtered = raw.hits().stream()
                .filter(h -> h.partIndex() < beforePartIndex)
                .limit(Math.max(1, topK))
                .toList();
        return new RetrievalResult(filtered, raw.degraded(), raw.modeUsed(), raw.latencyMs());
    }

    public RetrievalResult search(String query, int topK, String bvid, Mode mode) {
        long t0 = System.nanoTime();
        int k = Math.max(1, topK);

        if (mode == Mode.BM25_ONLY) {
            List<SearchHit> bm25 = repository.searchBm25(query, k, bvid);
            return finish("bm25_only", query, bm25, false, t0);
        }

        List<SearchHit> vectorHits = List.of();
        boolean vectorFailed = false;

        if (embeddingClient.isConfigured()) {
            try {
                vectorHits = searchVectorInternal(query, k * 2, bvid);
            } catch (Exception e) {
                vectorFailed = true;
            }
        } else {
            vectorFailed = true;
        }

        if (mode == Mode.VECTOR_ONLY) {
            List<SearchHit> clipped = vectorHits.size() > k ? vectorHits.subList(0, k) : vectorHits;
            return finish("vector_only", query, clipped, vectorFailed, t0);
        }

        // HYBRID 模式：BM25 + Vector -> RRF 融合；若向量路失败或无向量，降级纯 BM25
        List<SearchHit> bm25Hits = repository.searchBm25(query, k * 2, bvid);
        if (vectorFailed || vectorHits.isEmpty()) {
            List<SearchHit> fallback = bm25Hits.size() > k ? bm25Hits.subList(0, k) : bm25Hits;
            return finish("bm25_fallback", query, fallback, vectorFailed, t0);
        }

        List<SearchHit> fused = fuseRrf(bm25Hits, vectorHits, k, properties.rrfK());
        return finish("hybrid_rrf", query, fused, false, t0);
    }

    private List<SearchHit> searchVectorInternal(String query, int limit, String bvid) {
        List<StudyRepository.ChunkVectorRow> candidates = repository.loadChildEmbeddings(bvid);
        if (candidates.isEmpty()) {
            return List.of();
        }
        float[] qVec = embeddingClient.embedOne(query);
        double minSim = properties.minCosineSimilarity();

        record Scored(StudyRepository.ChunkVectorRow row, double sim) {
        }
        List<Scored> scored = new ArrayList<>();
        for (StudyRepository.ChunkVectorRow row : candidates) {
            double sim = FloatVectorCodec.cosineSimilarity(qVec, row.vector());
            if (sim >= minSim) {
                scored.add(new Scored(row, sim));
            }
        }
        scored.sort(Comparator.comparingDouble(Scored::sim).reversed());

        List<SearchHit> hits = new ArrayList<>();
        int count = Math.min(limit, scored.size());
        for (int i = 0; i < count; i++) {
            Scored s = scored.get(i);
            StudyRepository.ChunkVectorRow r = s.row();
            hits.add(new SearchHit(
                    r.chunkId(),
                    r.bvid(),
                    r.courseTitle(),
                    r.partIndex(),
                    r.videoTitle(),
                    r.startSec(),
                    r.endSec(),
                    Math.round(s.sim() * 10000.0) / 10000.0,
                    r.childText(),
                    r.childRawText(),
                    r.parentText(),
                    SearchHit.buildBilibiliJumpUrl(r.bvid(), r.partIndex(), r.startSec()),
                    List.of("semantic")
            ));
        }
        return hits;
    }

    static List<SearchHit> fuseRrf(List<SearchHit> bm25Hits, List<SearchHit> vectorHits, int topK, int rrfK) {
        Map<Long, Double> scores = new LinkedHashMap<>();
        Map<Long, SearchHit> byId = new LinkedHashMap<>();

        for (int i = 0; i < bm25Hits.size(); i++) {
            SearchHit h = bm25Hits.get(i);
            byId.putIfAbsent(h.chunkId(), h);
            scores.merge(h.chunkId(), 1.0 / (rrfK + i + 1), Double::sum);
        }
        for (int i = 0; i < vectorHits.size(); i++) {
            SearchHit h = vectorHits.get(i);
            byId.putIfAbsent(h.chunkId(), h);
            scores.merge(h.chunkId(), 1.0 / (rrfK + i + 1), Double::sum);
        }

        return scores.entrySet().stream()
                .sorted(Map.Entry.<Long, Double>comparingByValue().reversed())
                .limit(topK)
                .map(e -> {
                    SearchHit orig = byId.get(e.getKey());
                    double rrfScore = Math.round(e.getValue() * 100000.0) / 100000.0;
                    return new SearchHit(
                            orig.chunkId(),
                            orig.bvid(),
                            orig.courseTitle(),
                            orig.partIndex(),
                            orig.videoTitle(),
                            orig.startSec(),
                            orig.endSec(),
                            rrfScore,
                            orig.childText(),
                            orig.childRawText(),
                            orig.parentText(),
                            orig.jumpUrl(),
                            orig.matchedTerms()
                    );
                })
                .toList();
    }

    private RetrievalResult finish(String modeUsed, String query, List<SearchHit> hits, boolean degraded, long startNanos) {
        double latencyMs = Math.round(((System.nanoTime() - startNanos) / 1_000_000.0) * 100.0) / 100.0;
        List<Long> ids = hits.stream().map(SearchHit::chunkId).toList();
        repository.logTrace("retrieval_" + modeUsed, query, ids, degraded, true, latencyMs);
        return new RetrievalResult(hits, degraded, modeUsed, latencyMs);
    }
}
