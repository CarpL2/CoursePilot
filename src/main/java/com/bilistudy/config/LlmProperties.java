package com.bilistudy.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

@ConfigurationProperties(prefix = "bilistudy.llm")
public record LlmProperties(
        String provider,
        String baseUrl,
        String apiKey,
        String model,
        int timeoutSec,
        int maxRetries,
        int maxContextChars
) {
    @ConstructorBinding
    public LlmProperties {
        if (provider == null || provider.isBlank()) {
            provider = "deepseek";
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = defaultBaseUrlFor(provider);
        }
        if (model == null || model.isBlank()) {
            model = defaultModelFor(provider);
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

    public LlmProperties(
            String baseUrl,
            String apiKey,
            String model,
            int timeoutSec,
            int maxRetries,
            int maxContextChars
    ) {
        this("deepseek", baseUrl, apiKey, model, timeoutSec, maxRetries, maxContextChars);
    }

    private static String defaultBaseUrlFor(String provider) {
        String p = provider.toLowerCase();
        if (p.contains("anthropic") || p.contains("claude")) {
            return "https://api.anthropic.com/v1";
        }
        if (p.contains("gemini") || p.contains("google")) {
            return "https://generativelanguage.googleapis.com/v1beta";
        }
        return "https://api.deepseek.com/v1";
    }

    private static String defaultModelFor(String provider) {
        String p = provider.toLowerCase();
        if (p.contains("anthropic") || p.contains("claude")) {
            return "claude-3-5-sonnet-latest";
        }
        if (p.contains("gemini") || p.contains("google")) {
            return "gemini-2.5-flash";
        }
        return "deepseek-chat";
    }
}
