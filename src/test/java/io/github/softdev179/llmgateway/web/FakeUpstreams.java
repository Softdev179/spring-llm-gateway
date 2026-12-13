package io.github.softdev179.llmgateway.web;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fake OpenAI and Anthropic APIs on a random local port, built on the JDK's own HTTP server,
 * so the gateway's real HTTP adapters are exercised end to end without network or test libraries.
 */
final class FakeUpstreams {

    record Received(String path, Map<String, List<String>> headers, String body) {
    }

    final HttpServer server;
    /** HTTP status the fake OpenAI endpoint returns; 200 means a normal reply. */
    final AtomicInteger openAiStatus = new AtomicInteger(200);
    final List<Received> received = new CopyOnWriteArrayList<>();

    FakeUpstreams() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/openai/chat/completions", this::openAi);
        server.createContext("/anthropic/v1/messages", this::anthropic);
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void openAi(HttpExchange ex) throws IOException {
        record(ex);
        int status = openAiStatus.get();
        if (status != 200) {
            send(ex, status, "{\"error\":{\"message\":\"simulated failure\"}}");
            return;
        }
        send(ex, 200, """
                {"id":"chatcmpl-1","object":"chat.completion","created":1767225600,"model":"gpt-4o-mini",
                 "choices":[{"index":0,"message":{"role":"assistant","content":"Hello from OpenAI"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":1200,"completion_tokens":300,"total_tokens":1500}}""");
    }

    private void anthropic(HttpExchange ex) throws IOException {
        record(ex);
        send(ex, 200, """
                {"id":"msg_1","type":"message","role":"assistant","model":"claude-3-5-haiku-latest",
                 "content":[{"type":"text","text":"Hello from Claude"}],
                 "stop_reason":"end_turn","usage":{"input_tokens":1000,"output_tokens":200}}""");
    }

    private void record(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        received.add(new Received(ex.getRequestURI().getPath(), Map.copyOf(ex.getRequestHeaders()), body));
    }

    private static void send(HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
