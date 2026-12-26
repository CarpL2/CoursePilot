package com.bilistudy.runtime;

import com.bilistudy.config.LlmProperties;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * 基于 Java 21 标准 HttpClient + Jackson 的 OpenAI-compatible 协议薄封装。
 * 兼容 DeepSeek / Qwen / OpenAI / 本地 Ollama，统一管理超时、有限重试、截断检测与错误归一化。
 */
@Component
public class OpenAiCompatibleLlmClient implements LlmClient {

    private final LlmProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OpenAiCompatibleLlmClient(LlmProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(15, properties.timeoutSec())))
                .build();
    }

    @Override
    public Response chat(Request request) {
        if (properties.apiKey() == null || properties.apiKey().isBlank()) {
            throw new LlmException(
                    ErrorCode.CONFIG_MISSING,
                    "LLM API key is not configured (set DEEPSEEK_API_KEY or bilistudy.llm.api-key)"
            );
        }

        String payload = buildRequestPayload(request);
        String endpoint = normalizeEndpoint(properties.baseUrl());
        HttpRequest httpRequest = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(properties.timeoutSec()))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + properties.apiKey().trim())
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();

        int maxAttempts = 1 + Math.max(0, properties.maxRetries());
        LlmException lastError = null;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            long t0 = System.nanoTime();
            try {
                HttpResponse<String> resp = httpClient.send(
                        httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
                );
                double latencyMs = (System.nanoTime() - t0) / 1_000_000.0;
                int status = resp.statusCode();
                if (status >= 200 && status < 300) {
                    return parseChatCompletionResponse(resp.body(), latencyMs);
                }
                if (status == 429) {
                    lastError = new LlmException(ErrorCode.RATE_LIMITED, "LLM rate limited (HTTP 429)");
                } else {
                    lastError = new LlmException(ErrorCode.HTTP_ERROR, "LLM HTTP error: status=" + status);
                }
                if (status < 500 && status != 429) {
                    throw lastError;
                }
            } catch (HttpTimeoutException e) {
                lastError = new LlmException(ErrorCode.TIMEOUT, "LLM request timed out", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new LlmException(ErrorCode.TIMEOUT, "LLM request interrupted", e);
            } catch (IOException e) {
                lastError = new LlmException(ErrorCode.HTTP_ERROR, "LLM I/O error: " + e.getMessage(), e);
            }
        }
        throw lastError != null ? lastError : new LlmException(ErrorCode.HTTP_ERROR, "LLM call failed");
    }

    String buildRequestPayload(Request request) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", properties.model());
        root.put("temperature", request.temperature());
        if (request.maxTokens() != null && request.maxTokens() > 0) {
            root.put("max_tokens", request.maxTokens());
        }
        if (request.jsonMode()) {
            ObjectNode format = objectMapper.createObjectNode();
            format.put("type", "json_object");
            root.set("response_format", format);
        }

        ArrayNode msgs = objectMapper.createArrayNode();
        for (Message m : request.messages()) {
            ObjectNode node = objectMapper.createObjectNode();
            node.put("role", m.role());
            node.put("content", m.content());
            msgs.add(node);
        }
        root.set("messages", msgs);

        try {
            return objectMapper.writeValueAsString(root);
        } catch (IOException e) {
            throw new LlmException(ErrorCode.PARSE_ERROR, "Failed to serialize LLM request", e);
        }
    }

    public Response parseChatCompletionResponse(String body, double latencyMs) {
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                throw new LlmException(ErrorCode.PARSE_ERROR, "LLM response missing choices array");
            }
            JsonNode first = choices.get(0);
            String content = first.path("message").path("content").asText("");
            String finishReason = first.path("finish_reason").asText("stop");
            boolean truncated = "length".equalsIgnoreCase(finishReason);

            JsonNode usage = root.path("usage");
            int tokensIn = usage.path("prompt_tokens").asInt(0);
            int tokensOut = usage.path("completion_tokens").asInt(0);

            return new Response(
                    content,
                    tokensIn,
                    tokensOut,
                    truncated,
                    finishReason,
                    Math.round(latencyMs * 100.0) / 100.0
            );
        } catch (LlmException e) {
            throw e;
        } catch (Exception e) {
            throw new LlmException(ErrorCode.PARSE_ERROR, "Failed to parse LLM JSON response", e);
        }
    }

    static String normalizeEndpoint(String baseUrl) {
        String trimmed = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        if (trimmed.endsWith("/chat/completions")) {
            return trimmed;
        }
        return trimmed + "/chat/completions";
    }
}
