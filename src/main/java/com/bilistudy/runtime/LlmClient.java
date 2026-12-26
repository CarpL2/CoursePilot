package com.bilistudy.runtime;

import java.util.List;

/**
 * 自研薄大模型客户端抽象接口（不依赖 Spring AI / LangChain4j）。
 * 生产由 OpenAiCompatibleLlmClient 实现，离线测试可注入 FakeLlmClient。
 */
public interface LlmClient {

    record Message(String role, String content) {
        public static Message system(String content) {
            return new Message("system", content);
        }

        public static Message user(String content) {
            return new Message("user", content);
        }
    }

    record Request(
            List<Message> messages,
            double temperature,
            Integer maxTokens,
            boolean jsonMode
    ) {
        public static Request text(List<Message> messages, double temperature, Integer maxTokens) {
            return new Request(messages, temperature, maxTokens, false);
        }

        public static Request json(List<Message> messages, double temperature, Integer maxTokens) {
            return new Request(messages, temperature, maxTokens, true);
        }
    }

    record Response(
            String content,
            int tokensIn,
            int tokensOut,
            boolean truncated,
            String finishReason,
            double latencyMs
    ) {
    }

    enum ErrorCode {
        CONFIG_MISSING,
        TIMEOUT,
        RATE_LIMITED,
        HTTP_ERROR,
        PARSE_ERROR
    }

    class LlmException extends RuntimeException {
        private final ErrorCode code;

        public LlmException(ErrorCode code, String message) {
            super(message);
            this.code = code;
        }

        public LlmException(ErrorCode code, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
        }

        public ErrorCode getCode() {
            return code;
        }
    }

    Response chat(Request request);
}
