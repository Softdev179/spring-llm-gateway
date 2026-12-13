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
 * Any API that speaks OpenAI's POST /v1/chat/completions: OpenAI itself, Ollama, vLLM,
 * LM Studio, Groq, Together, and Azure OpenAI through a compatible endpoint.
 * The base URL should end before "/chat/completions", e.g. https://api.openai.com/v1.
 */
public class OpenAiCompatibleProvider implements Provider {

    private final String name;
    private final RestClient http;
    private final String apiKey;

    public OpenAiCompatibleProvider(String name, RestClient http, String apiKey) {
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
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", request.model());
        body.put("messages", request.messages());
        if (request.temperature() != null) body.put("temperature", request.temperature());
        if (request.maxTokens() != null) body.put("max_tokens", request.maxTokens());

        JsonNode json = HttpProviderSupport.call(name, () -> http.post()
                .uri("/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .headers(h -> {
                    if (apiKey != null && !apiKey.isBlank()) h.setBearerAuth(apiKey);
                })
                .body(body)
                .retrieve()
                .body(JsonNode.class));
        return parse(json);
    }

    private Chat.Response parse(JsonNode json) {
        if (json == null || !json.has("choices")) {
            throw ProviderException.fromStatus(name, 502, "response has no 'choices'", null);
        }
        List<Chat.Choice> choices = new ArrayList<>();
        for (JsonNode c : json.get("choices")) {
            JsonNode m = c.path("message");
            choices.add(new Chat.Choice(c.path("index").asInt(0),
                    new Chat.Message(m.path("role").asText("assistant"), m.path("content").asText("")),
                    c.path("finish_reason").asText("stop")));
        }
        JsonNode u = json.path("usage");
        Chat.Usage usage = Chat.Usage.of(u.path("prompt_tokens").asInt(0), u.path("completion_tokens").asInt(0));
        return new Chat.Response(json.path("id").asText("chatcmpl-" + System.nanoTime()), "chat.completion",
                json.path("created").asLong(System.currentTimeMillis() / 1000), json.path("model").asText(""),
                choices, usage);
    }
}
