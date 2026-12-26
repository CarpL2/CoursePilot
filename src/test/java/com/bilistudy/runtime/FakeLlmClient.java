package com.bilistudy.runtime;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Function;

/**
 * 离线单元测试专用可编程 FakeLlmClient（类似 ElsePage 的 FakeModelClient）。
 */
public class FakeLlmClient implements LlmClient {

    private final Deque<Function<Request, Response>> handlers = new ArrayDeque<>();
    private final List<Request> recordedRequests = new ArrayList<>();

    public FakeLlmClient enqueueText(String content) {
        handlers.addLast(req -> new Response(content, 100, 40, false, "stop", 5.0));
        return this;
    }

    public FakeLlmClient enqueueHandler(Function<Request, Response> handler) {
        handlers.addLast(handler);
        return this;
    }

    public FakeLlmClient enqueueFailure(ErrorCode code, String message) {
        handlers.addLast(req -> {
            throw new LlmException(code, message);
        });
        return this;
    }

    @Override
    public Response chat(Request request) {
        recordedRequests.add(request);
        if (handlers.isEmpty()) {
            throw new IllegalStateException("FakeLlmClient has no queued response for request");
        }
        return handlers.removeFirst().apply(request);
    }

    public List<Request> getRecordedRequests() {
        return List.copyOf(recordedRequests);
    }
}
