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
 * Anthropic Claude Messages API 原生协议适配器（/v1/messages）。
 * 协议差异适配：x-api-key + anthropic-version 认证头、顶层 system 字段、content[].text 提取、max_tokens 截断归一化。
 */
@Component
public class AnthropicMessagesLlmClient implements LlmClient {

    private static final String ANTHROPIC_VERSION = "2023-06-01";

    private final LlmProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public AnthropicMessagesLlmClient(LlmProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(15, properties.timeoutSec())))
                .build();
    }

    @Override
    public Response chat(Request request) {
        if (properties.apiKey() == null || properties.apiKey().isBlank()) {
            throw new LlmException(ErrorCode.CONFIG_MISSING, "Anthropic API key is not configured");
        }
        String payload = buildRequestPayload(request);
        String endpoint = normalizeEndpoint(properties.baseUrl());
        HttpRequest httpReq = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(properties.timeoutSec()))
                .header("Content-Type", "application/json")
                .header("x-api-key", properties.apiKey().trim())
                .header("anthropic-version", ANTHROPIC_VERSION)
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();

        long t0 = System.nanoTime();
        try {
            HttpResponse<String> resp = httpClient.send(
                    httpReq, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
            );
            double latencyMs = (System.nanoTime() - t0) / 1_000_000.0;
            int status = resp.statusCode();
            if (status >= 200 && status < 300) {
                return parseResponse(resp.body(), latencyMs);
            }
            if (status == 429) {
                throw new LlmException(ErrorCode.RATE_LIMITED, "Anthropic rate limited (HTTP 429)");
            }
            throw new LlmException(ErrorCode.HTTP_ERROR, "Anthropic HTTP error: status=" + status);
        } catch (HttpTimeoutException e) {
            throw new LlmException(ErrorCode.TIMEOUT, "Anthropic request timed out", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException(ErrorCode.TIMEOUT, "Anthropic request interrupted", e);
        } catch (IOException e) {
            throw new LlmException(ErrorCode.HTTP_ERROR, "Anthropic I/O error: " + e.getMessage(), e);
        }
    }

    public String buildRequestPayload(Request request) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", properties.model());
        root.put("temperature", request.temperature());
        root.put("max_tokens", request.maxTokens() != null && request.maxTokens() > 0 ? request.maxTokens() : 1024);

        StringBuilder systemBuf = new StringBuilder();
        ArrayNode messages = objectMapper.createArrayNode();
        for (Message m : request.messages()) {
            if ("system".equalsIgnoreCase(m.role())) {
                if (!systemBuf.isEmpty()) {
                    systemBuf.append("\n\n");
                }
                systemBuf.append(m.content());
            } else {
                ObjectNode msg = objectMapper.createObjectNode();
                msg.put("role", "assistant".equalsIgnoreCase(m.role()) ? "assistant" : "user");
                msg.put("content", m.content());
                messages.add(msg);
            }
        }
        if (!systemBuf.isEmpty()) {
            root.put("system", systemBuf.toString());
        }
        root.set("messages", messages);

        try {
            return objectMapper.writeValueAsString(root);
        } catch (IOException e) {
            throw new LlmException(ErrorCode.PARSE_ERROR, "Failed to serialize Anthropic request", e);
        }
    }

    public Response parseResponse(String body, double latencyMs) {
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode contentArr = root.path("content");
            if (!contentArr.isArray() || contentArr.isEmpty()) {
                throw new LlmException(ErrorCode.PARSE_ERROR, "Anthropic response missing content array");
            }
            StringBuilder text = new StringBuilder();
            for (JsonNode block : contentArr) {
                if ("text".equals(block.path("type").asText("text"))) {
                    text.append(block.path("text").asText(""));
                }
            }
            String stopReason = root.path("stop_reason").asText("end_turn");
            boolean truncated = "max_tokens".equalsIgnoreCase(stopReason);
            JsonNode usage = root.path("usage");
            int tokensIn = usage.path("input_tokens").asInt(0);
            int tokensOut = usage.path("output_tokens").asInt(0);

            return new Response(
                    text.toString(),
                    tokensIn,
                    tokensOut,
                    truncated,
                    stopReason,
                    Math.round(latencyMs * 100.0) / 100.0
            );
        } catch (LlmException e) {
            throw e;
        } catch (Exception e) {
            throw new LlmException(ErrorCode.PARSE_ERROR, "Failed to parse Anthropic JSON response", e);
        }
    }

    static String normalizeEndpoint(String baseUrl) {
        String trimmed = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        return trimmed.endsWith("/messages") ? trimmed : trimmed + "/messages";
    }
}
