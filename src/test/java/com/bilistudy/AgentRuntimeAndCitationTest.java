package com.bilistudy;

import com.bilistudy.config.LlmProperties;
import com.bilistudy.runtime.CitationValidator;
import com.bilistudy.runtime.EvidenceBundle;
import com.bilistudy.runtime.EvidenceItem;
import com.bilistudy.runtime.LlmClient;
import com.bilistudy.runtime.OpenAiCompatibleLlmClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentRuntimeAndCitationTest {

    private static EvidenceBundle sampleBundle() {
        EvidenceItem e1 = new EvidenceItem(
                "E1", 101L, "BV1TEST", 1, "P1 介绍",
                89.0, 132.0,
                "SDD 是规范驱动编程，区别于直接凭感觉的 Vibe Coding",
                "完整章节上下文",
                "https://www.bilibili.com/video/BV1TEST?p=1&t=89"
        );
        return new EvidenceBundle(List.of(e1), false);
    }

    @Test
    void testCitationValidatorAcceptsValidRefAndTimestamp() {
        String answer = "SDD 是规范驱动编程 [E1]，老师在 [p1 01:30] 进行了详细对比。";
        CitationValidator.ValidationResult result = CitationValidator.validate(answer, sampleBundle());

        assertThat(result.valid()).isTrue();
        assertThat(result.invalidCitations()).isEmpty();
        assertThat(result.citedEvidences()).hasSize(1);
        assertThat(result.citedEvidences().get(0).id()).isEqualTo("E1");
        assertThat(result.sanitizedAnswer()).contains("[E1]").contains("[p1 01:30]");
    }

    @Test
    void testCitationValidatorBlocksOutOfRangeRefAndHallucinatedTimestamp() {
        String answer = "根据课程内容 [E1]，另外在 [E99] 以及 [p1 59:59] 也提到了分布式锁。";
        CitationValidator.ValidationResult result = CitationValidator.validate(answer, sampleBundle());

        assertThat(result.valid()).isFalse();
        assertThat(result.invalidCitations()).containsExactly("[E99]", "[p1 59:59]");
        assertThat(result.citedEvidences()).hasSize(1);
        assertThat(result.sanitizedAnswer()).doesNotContain("[E99]");
        assertThat(result.sanitizedAnswer()).doesNotContain("[p1 59:59]");
        assertThat(result.sanitizedAnswer()).contains("[已拦截未验证时间戳]");
    }

    @Test
    void testOpenAiCompatibleClientMissingKeyThrowsTypedError() {
        LlmProperties props = new LlmProperties("https://api.deepseek.com/v1", "", "deepseek-chat", 10, 0, 8000);
        OpenAiCompatibleLlmClient client = new OpenAiCompatibleLlmClient(props, new ObjectMapper());

        LlmClient.Request req = LlmClient.Request.text(List.of(LlmClient.Message.user("hi")), 0.2, 200);
        assertThatThrownBy(() -> client.chat(req))
                .isInstanceOf(LlmClient.LlmException.class)
                .extracting(e -> ((LlmClient.LlmException) e).getCode())
                .isEqualTo(LlmClient.ErrorCode.CONFIG_MISSING);
    }

    @Test
    void testOpenAiCompatibleClientParsesResponseAndTruncation() {
        LlmProperties props = new LlmProperties("https://api.deepseek.com/v1", "sk-test", "deepseek-chat", 10, 0, 8000);
        OpenAiCompatibleLlmClient client = new OpenAiCompatibleLlmClient(props, new ObjectMapper());

        String json = """
                {
                  "choices": [
                    {
                      "message": {"role": "assistant", "content": "答案依据 [E1]"},
                      "finish_reason": "length"
                    }
                  ],
                  "usage": {"prompt_tokens": 120, "completion_tokens": 64}
                }
                """;
        LlmClient.Response resp = client.parseChatCompletionResponse(json, 312.5);
        assertThat(resp.content()).isEqualTo("答案依据 [E1]");
        assertThat(resp.tokensIn()).isEqualTo(120);
        assertThat(resp.tokensOut()).isEqualTo(64);
        assertThat(resp.truncated()).isTrue();
        assertThat(resp.finishReason()).isEqualTo("length");
    }
}
