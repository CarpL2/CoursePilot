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
 * Google Gemini generateContent 原生协议适配器（/v1beta/models/{model}:generateContent）。
 * 协议差异适配：systemInstruction、contents[].parts[].text、generationConfig.responseMimeType、MAX_TOKENS 截断归一化。
 */
@Component
public class GeminiGenerateContentLlmClient implements LlmClient {

    private final LlmProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public GeminiGenerateContentLlmClient(LlmProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(15, properties.timeoutSec())))
                .build();
    }

    @Override
    public Response chat(Request request) {
        if (properties.apiKey() == null || properties.apiKey().isBlank()) {
            throw new LlmException(ErrorCode.CONFIG_MISSING, "Gemini API key is not configured");
        }
        String payload = buildRequestPayload(request);
        String endpoint = buildEndpoint(properties.baseUrl(), properties.model());
        HttpRequest httpReq = HttpRequest.newBuilder()
                .uri(URI.create(endpoint))
                .timeout(Duration.ofSeconds(properties.timeoutSec()))
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", properties.apiKey().trim())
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
                throw new LlmException(ErrorCode.RATE_LIMITED, "Gemini rate limited (HTTP 429)");
            }
            throw new LlmException(ErrorCode.HTTP_ERROR, "Gemini HTTP error: status=" + status);
        } catch (HttpTimeoutException e) {
            throw new LlmException(ErrorCode.TIMEOUT, "Gemini request timed out", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException(ErrorCode.TIMEOUT, "Gemini request interrupted", e);
        } catch (IOException e) {
            throw new LlmException(ErrorCode.HTTP_ERROR, "Gemini I/O error: " + e.getMessage(), e);
        }
    }

    public String buildRequestPayload(Request request) {
        ObjectNode root = objectMapper.createObjectNode();
        StringBuilder systemBuf = new StringBuilder();
        ArrayNode contents = objectMapper.createArrayNode();

        for (Message m : request.messages()) {
            if ("system".equalsIgnoreCase(m.role())) {
                if (!systemBuf.isEmpty()) {
                    systemBuf.append("\n\n");
                }
                systemBuf.append(m.content());
            } else {
                ObjectNode content = objectMapper.createObjectNode();
                content.put("role", "assistant".equalsIgnoreCase(m.role()) ? "model" : "user");
                ArrayNode parts = objectMapper.createArrayNode();
                ObjectNode part = objectMapper.createObjectNode();
                part.put("text", m.content());
                parts.add(part);
                content.set("parts", parts);
                contents.add(content);
            }
        }
        if (!systemBuf.isEmpty()) {
            ObjectNode sysInst = objectMapper.createObjectNode();
            ArrayNode parts = objectMapper.createArrayNode();
            ObjectNode part = objectMapper.createObjectNode();
            part.put("text", systemBuf.toString());
            parts.add(part);
            sysInst.set("parts", parts);
            root.set("systemInstruction", sysInst);
        }
        root.set("contents", contents);

        ObjectNode genConfig = objectMapper.createObjectNode();
        genConfig.put("temperature", request.temperature());
        if (request.maxTokens() != null && request.maxTokens() > 0) {
            genConfig.put("maxOutputTokens", request.maxTokens());
        }
        if (request.jsonMode()) {
            genConfig.put("responseMimeType", "application/json");
        }
        root.set("generationConfig", genConfig);

        try {
            return objectMapper.writeValueAsString(root);
        } catch (IOException e) {
            throw new LlmException(ErrorCode.PARSE_ERROR, "Failed to serialize Gemini request", e);
        }
    }

    public Response parseResponse(String body, double latencyMs) {
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode candidates = root.path("candidates");
            if (!candidates.isArray() || candidates.isEmpty()) {
                throw new LlmException(ErrorCode.PARSE_ERROR, "Gemini response missing candidates array");
            }
            JsonNode first = candidates.get(0);
            JsonNode parts = first.path("content").path("parts");
            StringBuilder text = new StringBuilder();
            if (parts.isArray()) {
                for (JsonNode p : parts) {
                    text.append(p.path("text").asText(""));
                }
            }
            String finishReason = first.path("finishReason").asText("STOP");
            boolean truncated = "MAX_TOKENS".equalsIgnoreCase(finishReason);
            JsonNode usage = root.path("usageMetadata");
            int tokensIn = usage.path("promptTokenCount").asInt(0);
            int tokensOut = usage.path("candidatesTokenCount").asInt(0);

            return new Response(
                    text.toString(),
                    tokensIn,
                    tokensOut,
                    truncated,
                    finishReason,
                    Math.round(latencyMs * 100.0) / 100.0
            );
        } catch (LlmException e) {
            throw e;
        } catch (Exception e) {
            throw new LlmException(ErrorCode.PARSE_ERROR, "Failed to parse Gemini JSON response", e);
        }
    }

    static String buildEndpoint(String baseUrl, String model) {
        String trimmed = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        if (trimmed.contains(":generateContent")) {
            return trimmed;
        }
        return trimmed + "/models/" + model + ":generateContent";
    }
}
