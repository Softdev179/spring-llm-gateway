package io.github.softdev179.llmgateway.core;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** Scripted provider for unit tests: replies with queued outcomes and records what it received. */
final class FakeProvider implements Provider {

    private final String name;
    private final Deque<Object> script = new ArrayDeque<>();
    final List<Chat.Request> received = new ArrayList<>();

    FakeProvider(String name) {
        this.name = name;
    }

    FakeProvider replies(String text, int promptTokens, int completionTokens) {
        script.add(new Chat.Response("id-" + name, "chat.completion", 1L, "upstream",
                List.of(new Chat.Choice(0, new Chat.Message("assistant", text), "stop")),
                Chat.Usage.of(promptTokens, completionTokens)));
        return this;
    }

    FakeProvider fails(int status) {
        script.add(ProviderException.fromStatus(name, status, "HTTP " + status, null));
        return this;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Chat.Response complete(Chat.Request request) {
        received.add(request);
        Object next = script.isEmpty() ? null : script.poll();
        if (next == null) throw new IllegalStateException(name + ": no scripted reply left");
        if (next instanceof ProviderException e) throw e;
        return (Chat.Response) next;
    }
}
