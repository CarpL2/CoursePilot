package com.bilistudy.runtime;

import com.bilistudy.config.LlmProperties;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * 多协议 LLM 客户端策略路由器（Adapter + Factory 模式）。
 * 根据 bilistudy.llm.provider 将统一 LlmClient 调用路由至 OpenAI-compatible / Anthropic / Gemini 适配器，
 * 使上层 Agent 工作流与底层模型厂商协议完全解耦。
 */
@Primary
@Component
public class RoutingLlmClient implements LlmClient {

    private final LlmProperties properties;
    private final OpenAiCompatibleLlmClient openAiClient;
    private final AnthropicMessagesLlmClient anthropicClient;
    private final GeminiGenerateContentLlmClient geminiClient;

    public RoutingLlmClient(
            LlmProperties properties,
            OpenAiCompatibleLlmClient openAiClient,
            AnthropicMessagesLlmClient anthropicClient,
            GeminiGenerateContentLlmClient geminiClient
    ) {
        this.properties = properties;
        this.openAiClient = openAiClient;
        this.anthropicClient = anthropicClient;
        this.geminiClient = geminiClient;
    }

    public LlmClient resolveAdapter() {
        String p = properties.provider() == null ? "deepseek" : properties.provider().toLowerCase(Locale.ROOT);
        if (p.contains("anthropic") || p.contains("claude")) {
            return anthropicClient;
        }
        if (p.contains("gemini") || p.contains("google")) {
            return geminiClient;
        }
        return openAiClient;
    }

    @Override
    public Response chat(Request request) {
        return resolveAdapter().chat(request);
    }
}
