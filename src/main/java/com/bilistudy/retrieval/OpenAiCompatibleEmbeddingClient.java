package com.bilistudy.retrieval;

import com.bilistudy.config.EmbeddingProperties;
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
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 基于 Java 21 HttpClient 的 OpenAI-compatible Embeddings 薄客户端。
 * 兼容 SiliconFlow (bge-m3) / DashScope / OpenAI / 本地 Ollama。
 */
@Component
public class OpenAiCompatibleEmbeddingClient implements EmbeddingClient {

    private final EmbeddingProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public OpenAiCompatibleEmbeddingClient(EmbeddingProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(10, properties.timeoutSec())))
                .build();
    }

    @Override
    public String modelName() {
        return properties.model();
    }

    @Override
    public boolean isConfigured() {
        return properties.apiKey() != null && !properties.apiKey().isBlank();
    }

    @Override
    public List<float[]> embed(List<String> texts) {
        if (!isConfigured()) {
            throw new EmbeddingException("Embedding API key is not configured");
        }
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        try {
            ObjectNode root = objectMapper.createObjectNode();
            root.put("model", properties.model());
            ArrayNode input = objectMapper.createArrayNode();
            for (String t : texts) {
                input.add(t == null ? "" : t);
            }
            root.set("input", input);

            String endpoint = normalizeEndpoint(properties.baseUrl());
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(properties.timeoutSec()))
                    .header("Content-Type", "application/json")
                    .header("Authorization", "Bearer " + properties.apiKey().trim())
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(root), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
                throw new EmbeddingException("Embedding HTTP error: status=" + resp.statusCode());
            }
            return parseEmbeddingResponse(resp.body());
        } catch (EmbeddingException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new EmbeddingException("Embedding request interrupted", e);
        } catch (IOException e) {
            throw new EmbeddingException("Embedding I/O error: " + e.getMessage(), e);
        }
    }

    public List<float[]> parseEmbeddingResponse(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            JsonNode data = root.path("data");
            if (!data.isArray()) {
                throw new EmbeddingException("Embedding response missing data array");
            }
            List<IndexedVector> items = new ArrayList<>();
            int fallbackIdx = 0;
            for (JsonNode node : data) {
                int idx = node.path("index").asInt(fallbackIdx++);
                JsonNode emb = node.path("embedding");
                float[] vec = new float[emb.size()];
                for (int i = 0; i < emb.size(); i++) {
                    vec[i] = (float) emb.get(i).asDouble();
                }
                items.add(new IndexedVector(idx, vec));
            }
            items.sort(Comparator.comparingInt(IndexedVector::index));
            return items.stream().map(IndexedVector::vector).toList();
        } catch (EmbeddingException e) {
            throw e;
        } catch (Exception e) {
            throw new EmbeddingException("Failed to parse embedding JSON", e);
        }
    }

    private record IndexedVector(int index, float[] vector) {
    }

    static String normalizeEndpoint(String baseUrl) {
        String trimmed = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        return trimmed.endsWith("/embeddings") ? trimmed : trimmed + "/embeddings";
    }
}
