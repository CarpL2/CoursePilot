package com.bilistudy.eval;

import com.bilistudy.retrieval.EmbeddingClient;
import com.bilistudy.storage.FtsTokenizer;

import java.util.List;

/**
 * 确定性离线特征哈希向量编码器（256 维 L2 归一化）。
 * 专用于离线可复现消融评测与无外网环境的回归测试，确保每次跑分结果 100% 确定可复现。
 */
public class HashingEmbeddingClient implements EmbeddingClient {

    private final int dim;

    public HashingEmbeddingClient() {
        this(256);
    }

    public HashingEmbeddingClient(int dim) {
        this.dim = dim;
    }

    @Override
    public String modelName() {
        return "local-hash-" + dim;
    }

    @Override
    public boolean isConfigured() {
        return true;
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        return texts.stream().map(this::encode).toList();
    }

    private float[] encode(String text) {
        float[] vec = new float[dim];
        String tokenized = FtsTokenizer.tokenize(text);
        if (tokenized.isEmpty()) {
            return vec;
        }
        String[] tokens = tokenized.split("\\s+");
        for (String tok : tokens) {
            if (tok.isEmpty()) {
                continue;
            }
            int bucket = Math.floorMod(tok.hashCode(), dim);
            // 英文词和中文二元词权重高于孤立单字
            float weight = (tok.length() >= 2) ? 1.5f : 0.6f;
            vec[bucket] += weight;
        }
        double norm = 0.0;
        for (float v : vec) {
            norm += (double) v * v;
        }
        norm = Math.sqrt(norm);
        if (norm > 0.0) {
            for (int i = 0; i < dim; i++) {
                vec[i] = (float) (vec[i] / norm);
            }
        }
        return vec;
    }
}
