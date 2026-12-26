package com.bilistudy.retrieval;

import java.util.List;

/**
 * 向量化客户端接口（兼容任意 OpenAI-compatible Embeddings API 及离线测试桩）。
 */
public interface EmbeddingClient {

    class EmbeddingException extends RuntimeException {
        public EmbeddingException(String message) {
            super(message);
        }

        public EmbeddingException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    String modelName();

    boolean isConfigured();

    List<float[]> embed(List<String> texts);

    default float[] embedOne(String text) {
        List<float[]> res = embed(List.of(text));
        if (res.isEmpty()) {
            throw new EmbeddingException("Embedding response is empty");
        }
        return res.get(0);
    }
}
