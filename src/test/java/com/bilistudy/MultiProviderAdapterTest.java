package com.bilistudy;

import com.bilistudy.config.LlmProperties;
import com.bilistudy.runtime.AnthropicMessagesLlmClient;
import com.bilistudy.runtime.GeminiGenerateContentLlmClient;
import com.bilistudy.runtime.LlmClient;
import com.bilistudy.runtime.OpenAiCompatibleLlmClient;
import com.bilistudy.runtime.RoutingLlmClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MultiProviderAdapterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void testAnthropicAdapterBuildsTopLevelSystemAndParsesMaxTokensTruncation() throws Exception {
        LlmProperties props = new LlmProperties("anthropic", "https://api.anthropic.com/v1", "sk-ant", "claude-3-5-sonnet-latest", 30, 0, 8000);
        AnthropicMessagesLlmClient client = new AnthropicMessagesLlmClient(props, MAPPER);

        LlmClient.Request req = LlmClient.Request.text(List.of(
                LlmClient.Message.system("仅基于 [E1] 回答"),
                LlmClient.Message.user("解释 SDD")
        ), 0.2, 512);

        JsonNode payload = MAPPER.readTree(client.buildRequestPayload(req));
        assertThat(payload.path("system").asText()).isEqualTo("仅基于 [E1] 回答");
        assertThat(payload.path("messages")).hasSize(1);
        assertThat(payload.path("messages").get(0).path("role").asText()).isEqualTo("user");

        String rawResp = """
                {
                  "content": [{"type": "text", "text": "SDD 是规范驱动编程 [E1]"}],
                  "stop_reason": "max_tokens",
                  "usage": {"input_tokens": 180, "output_tokens": 64}
                }
                """;
        LlmClient.Response resp = client.parseResponse(rawResp, 210.0);
        assertThat(resp.content()).isEqualTo("SDD 是规范驱动编程 [E1]");
        assertThat(resp.truncated()).isTrue();
        assertThat(resp.tokensIn()).isEqualTo(180);
        assertThat(resp.tokensOut()).isEqualTo(64);
    }

    @Test
    void testGeminiAdapterBuildsSystemInstructionJsonModeAndParsesUsage() throws Exception {
        LlmProperties props = new LlmProperties("gemini", "https://generativelanguage.googleapis.com/v1beta", "AIza-test", "gemini-2.5-flash", 30, 0, 8000);
        GeminiGenerateContentLlmClient client = new GeminiGenerateContentLlmClient(props, MAPPER);

        LlmClient.Request req = LlmClient.Request.json(List.of(
                LlmClient.Message.system("输出 JSON"),
                LlmClient.Message.user("对齐考点")
        ), 0.1, 300);

        JsonNode payload = MAPPER.readTree(client.buildRequestPayload(req));
        assertThat(payload.path("systemInstruction").path("parts").get(0).path("text").asText()).isEqualTo("输出 JSON");
        assertThat(payload.path("generationConfig").path("responseMimeType").asText()).isEqualTo("application/json");
        assertThat(payload.path("contents").get(0).path("role").asText()).isEqualTo("user");

        String rawResp = """
                {
                  "candidates": [
                    {
                      "content": {"parts": [{"text": "{\\"verdict\\":\\"must_watch\\"}"}]},
                      "finishReason": "MAX_TOKENS"
                    }
                  ],
                  "usageMetadata": {"promptTokenCount": 95, "candidatesTokenCount": 32}
                }
                """;
        LlmClient.Response resp = client.parseResponse(rawResp, 150.0);
        assertThat(resp.content()).contains("must_watch");
        assertThat(resp.truncated()).isTrue();
        assertThat(resp.tokensIn()).isEqualTo(95);
        assertThat(resp.tokensOut()).isEqualTo(32);
    }

    @Test
    void testRoutingLlmClientSelectsCorrectProtocolAdapter() {
        LlmProperties deepseekProps = new LlmProperties("deepseek", "", "k", "", 30, 0, 8000);
        LlmProperties claudeProps = new LlmProperties("anthropic", "", "k", "", 30, 0, 8000);
        LlmProperties geminiProps = new LlmProperties("gemini", "", "k", "", 30, 0, 8000);

        OpenAiCompatibleLlmClient openAi = new OpenAiCompatibleLlmClient(deepseekProps, MAPPER);
        AnthropicMessagesLlmClient anthropic = new AnthropicMessagesLlmClient(claudeProps, MAPPER);
        GeminiGenerateContentLlmClient gemini = new GeminiGenerateContentLlmClient(geminiProps, MAPPER);

        assertThat(new RoutingLlmClient(deepseekProps, openAi, anthropic, gemini).resolveAdapter()).isSameAs(openAi);
        assertThat(new RoutingLlmClient(claudeProps, openAi, anthropic, gemini).resolveAdapter()).isSameAs(anthropic);
        assertThat(new RoutingLlmClient(geminiProps, openAi, anthropic, gemini).resolveAdapter()).isSameAs(gemini);
    }
}
