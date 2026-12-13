package io.github.softdev179.llmgateway.provider;

import io.github.softdev179.llmgateway.core.Chat;
import io.github.softdev179.llmgateway.core.Provider;
import java.util.List;
import java.util.UUID;

/**
 * A provider that needs no API key: it echoes the last user message. Used for local demos and
 * for showing exactly what reached the "LLM" (for example, that PII was masked).
 */
public class MockProvider implements Provider {

    private final String name;

    public MockProvider(String name) {
        this.name = name;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Chat.Response complete(Chat.Request request) {
        String last = request.messages().get(request.messages().size() - 1).content();
        String reply = "[mock " + request.model() + "] You said: " + last;
        return new Chat.Response("mock-" + UUID.randomUUID(), "chat.completion", System.currentTimeMillis() / 1000,
                request.model(), List.of(new Chat.Choice(0, new Chat.Message("assistant", reply), "stop")),
                Chat.Usage.of(request.estimatedPromptTokens(), Math.max(1, reply.length() / 4)));
    }
}
