package io.github.softdev179.llmgateway.core;

/**
 * One upstream LLM API. Implementations translate the OpenAI-format request into the
 * provider's own format and back, and throw {@link ProviderException} on failure.
 */
public interface Provider {

    /** The name routes refer to, e.g. "openai", "anthropic", "ollama". */
    String name();

    /** @param request a request whose {@code model} is already the provider's own model id */
    Chat.Response complete(Chat.Request request);
}
