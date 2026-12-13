package io.github.softdev179.llmgateway.provider;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.softdev179.llmgateway.core.Chat;
import io.github.softdev179.llmgateway.core.Provider;
import io.github.softdev179.llmgateway.core.ProviderException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

/**
 * Adapter for Anthropic's Messages API (POST /v1/messages). It shows the real work a gateway
 * does: translating between API formats so clients only ever see one.
 *
 * <ul>
 *   <li>OpenAI puts system prompts in the messages list; Anthropic takes a top-level "system" field.</li>
 *   <li>Anthropic requires max_tokens; OpenAI doesn't, so a default is supplied.</li>
 *   <li>Auth is an "x-api-key" header plus an "anthropic-version" header, not a Bearer token.</li>
 *   <li>The reply is a list of content blocks, and stop reasons and usage fields have other names.</li>
 * </ul>
 */
public class AnthropicProvider implements Provider {

    static final String API_VERSION = "2023-06-01";
    static final int DEFAULT_MAX_TOKENS = 1024;

    private final String name;
    private final RestClient http;
    private final String apiKey;

    public AnthropicProvider(String name, RestClient http, String apiKey) {
        this.name = name;
        this.http = http;
        this.apiKey = apiKey;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public Chat.Response complete(Chat.Request request) {
        StringBuilder system = new StringBuilder();
        List<Map<String, String>> messages = new ArrayList<>();
        for (Chat.Message m : request.messages()) {
            if ("system".equals(m.role())) {
                if (system.length() > 0) system.append("\n\n");
                system.append(m.content());
            } else {
                messages.add(Map.of("role", m.role(), "content", m.content()));
            }
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", request.model());
        body.put("max_tokens", request.maxTokens() == null ? DEFAULT_MAX_TOKENS : request.maxTokens());
        if (system.length() > 0) body.put("system", system.toString());
        body.put("messages", messages);
        if (request.temperature() != null) body.put("temperature", Math.min(1.0, request.temperature()));

        JsonNode json = HttpProviderSupport.call(name, () -> http.post()
                .uri("/v1/messages")
                .contentType(MediaType.APPLICATION_JSON)
                .header("x-api-key", apiKey == null ? "" : apiKey)
                .header("anthropic-version", API_VERSION)
                .body(body)
                .retrieve()
                .body(JsonNode.class));
        return parse(json);
    }

    private Chat.Response parse(JsonNode json) {
        if (json == null || !json.has("content")) {
            throw ProviderException.fromStatus(name, 502, "response has no 'content'", null);
        }
        StringBuilder text = new StringBuilder();
        for (JsonNode block : json.get("content")) {
            if ("text".equals(block.path("type").asText())) text.append(block.path("text").asText());
        }
        String finish = switch (json.path("stop_reason").asText("end_turn")) {
            case "max_tokens" -> "length";
            case "tool_use" -> "tool_calls";
            default -> "stop";
        };
        JsonNode u = json.path("usage");
        return new Chat.Response(json.path("id").asText(), "chat.completion", System.currentTimeMillis() / 1000,
                json.path("model").asText(""),
                List.of(new Chat.Choice(0, new Chat.Message("assistant", text.toString()), finish)),
                Chat.Usage.of(u.path("input_tokens").asInt(0), u.path("output_tokens").asInt(0)));
    }
}
