package com.bilistudy.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "bilistudy.embedding")
public record EmbeddingProperties(
        String baseUrl,
        String apiKey,
        String model,
        int timeoutSec,
        double minCosineSimilarity,
        int rrfK
) {
    public EmbeddingProperties {
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = "https://api.siliconflow.cn/v1";
        }
        if (model == null || model.isBlank()) {
            model = "BAAI/bge-m3";
        }
        if (timeoutSec <= 0) {
            timeoutSec = 20;
        }
        if (minCosineSimilarity <= 0) {
            minCosineSimilarity = 0.20;
        }
        if (rrfK <= 0) {
            rrfK = 60;
        }
    }
}
