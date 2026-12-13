package io.github.softdev179.llmgateway.config;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Everything under {@code gateway.*} in application.yml. API keys are never written in the
 * file itself: they're ${ENV_VAR} placeholders, resolved from the environment or a secret store.
 */
@ConfigurationProperties(prefix = "gateway")
public record GatewayProperties(
        Map<String, ProviderConfig> providers,
        Map<String, List<String>> routes,
        List<TeamConfig> teams,
        @DefaultValue Map<String, PriceConfig> prices,
        @DefaultValue Breaker breaker,
        @DefaultValue Cache cache) {

    /** @param type openai (any OpenAI-compatible API: OpenAI, Azure OpenAI proxy, Ollama, vLLM), anthropic, or mock */
    public record ProviderConfig(String type, String baseUrl, String apiKey, @DefaultValue("30") int timeoutSeconds) {
    }

    public record TeamConfig(String name, String apiKey, @DefaultValue("60") int requestsPerMinute,
                             @DefaultValue("5.0") double dailyBudgetUsd, @DefaultValue Set<String> allowedRoutes) {
    }

    public record PriceConfig(double inputPerMillion, double outputPerMillion) {
    }

    public record Breaker(@DefaultValue("3") int failureThreshold, @DefaultValue("30") int openSeconds) {
    }

    public record Cache(@DefaultValue("1000") int maxEntries, @DefaultValue("600") int ttlSeconds) {
    }
}
