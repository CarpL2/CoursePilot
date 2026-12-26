package com.bilistudy.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "bilistudy.llm")
public record LlmProperties(
        String baseUrl,
        String apiKey,
        String model,
        int timeoutSec,
        int maxRetries,
        int maxContextChars
) {
    public LlmProperties {
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = "https://api.deepseek.com/v1";
        }
        if (model == null || model.isBlank()) {
            model = "deepseek-chat";
        }
        if (timeoutSec <= 0) {
            timeoutSec = 45;
        }
        if (maxRetries < 0) {
            maxRetries = 1;
        }
        if (maxContextChars <= 0) {
            maxContextChars = 12000;
        }
    }
}
