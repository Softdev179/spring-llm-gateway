package io.github.softdev179.llmgateway.core;

import java.util.Map;

/**
 * Price per million tokens for each upstream model, in USD, loaded from configuration
 * because prices change. A model with no price costs 0 and is reported, so a missing entry
 * shows up in the usage report instead of silently under-counting spend.
 */
public final class Pricing {

    public record Price(double inputPerMillion, double outputPerMillion) {
    }

    private final Map<String, Price> prices;

    public Pricing(Map<String, Price> prices) {
        this.prices = Map.copyOf(prices);
    }

    public boolean knows(String model) {
        return prices.containsKey(model);
    }

    public double costUsd(String model, Chat.Usage usage) {
        Price p = prices.get(model);
        if (p == null || usage == null) return 0.0;
        return usage.promptTokens() * p.inputPerMillion() / 1_000_000d
                + usage.completionTokens() * p.outputPerMillion() / 1_000_000d;
    }

    /** Worst-case cost of a request before it's sent: prompt estimate plus max_tokens of output. */
    public double estimateUsd(String model, Chat.Request request) {
        int output = request.maxTokens() == null ? 512 : request.maxTokens();
        return costUsd(model, Chat.Usage.of(request.estimatedPromptTokens(), output));
    }
}
