package io.github.softdev179.llmgateway.core;

import java.util.List;

/**
 * The OpenAI chat-completions wire format, which the gateway speaks to its clients.
 * Any OpenAI SDK can use the gateway by changing its base URL. JSON is snake_case
 * (max_tokens, finish_reason, prompt_tokens); Spring's Jackson maps it to these records.
 */
public final class Chat {

    public record Message(String role, String content) {
    }

    public record Request(String model, List<Message> messages, Double temperature, Integer maxTokens,
                          Boolean stream) {

        public void validate() {
            if (model == null || model.isBlank()) throw GatewayException.badRequest("'model' is required");
            if (messages == null || messages.isEmpty()) throw GatewayException.badRequest("'messages' must not be empty");
            for (Message m : messages) {
                if (m == null || m.role() == null || m.content() == null) {
                    throw GatewayException.badRequest("every message needs 'role' and 'content'");
                }
                if (!List.of("system", "user", "assistant").contains(m.role())) {
                    throw GatewayException.badRequest("unsupported role '" + m.role() + "'");
                }
            }
            if (temperature != null && (temperature < 0 || temperature > 2)) {
                throw GatewayException.badRequest("'temperature' must be between 0 and 2");
            }
            if (maxTokens != null && maxTokens <= 0) throw GatewayException.badRequest("'max_tokens' must be positive");
            if (Boolean.TRUE.equals(stream)) {
                throw GatewayException.badRequest("streaming is not supported by this gateway yet; set 'stream' to false");
            }
        }

        /** Same request, addressed to a concrete upstream model. */
        public Request withModel(String upstreamModel) {
            return new Request(upstreamModel, messages, temperature, maxTokens, false);
        }

        public Request withMessages(List<Message> newMessages) {
            return new Request(model, newMessages, temperature, maxTokens, stream);
        }

        /** Rough size estimate (4 characters ~ 1 token), used before the call for budget checks. */
        public int estimatedPromptTokens() {
            int chars = 0;
            for (Message m : messages) chars += m.content().length() + 4;
            return Math.max(1, chars / 4);
        }
    }

    public record Usage(int promptTokens, int completionTokens, int totalTokens) {
        public static Usage of(int prompt, int completion) {
            return new Usage(prompt, completion, prompt + completion);
        }
    }

    public record Choice(int index, Message message, String finishReason) {
    }

    public record Response(String id, String object, long created, String model, List<Choice> choices, Usage usage) {
    }

    private Chat() {
    }
}
