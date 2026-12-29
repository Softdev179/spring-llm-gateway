package io.github.softdev179.llmgateway.config;

import io.github.softdev179.llmgateway.core.Gateway;
import io.github.softdev179.llmgateway.core.Pricing;
import io.github.softdev179.llmgateway.core.Provider;
import io.github.softdev179.llmgateway.core.ResponseCache;
import io.github.softdev179.llmgateway.core.Target;
import io.github.softdev179.llmgateway.core.UsageLedger;
import io.github.softdev179.llmgateway.provider.AnthropicProvider;
import io.github.softdev179.llmgateway.provider.HttpProviderSupport;
import io.github.softdev179.llmgateway.provider.MockProvider;
import io.github.softdev179.llmgateway.provider.OpenAiCompatibleProvider;
import io.github.softdev179.llmgateway.web.MetricsObserver;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/** Builds the core objects from configuration. The core itself has no Spring dependency. */
@Configuration
public class GatewayConfig {

    @Bean
    List<Provider> providers(GatewayProperties props, RestClient.Builder builder,
                             @Value("${gateway.enabled-providers:}") List<String> enabled) {
        List<Provider> out = new ArrayList<>();
        if (props.providers() == null || props.providers().isEmpty()) {
            throw new IllegalStateException("gateway.providers is empty: configure at least one provider");
        }
        List<String> allow = enabled.stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
        props.providers().forEach((name, p) -> {
            if (!allow.isEmpty() && !allow.contains(name)) {
                return; // not built at all, so no route can reach it
            }
            String type = p.type() == null ? "" : p.type().toLowerCase();
            switch (type) {
                case "openai" -> out.add(new OpenAiCompatibleProvider(name,
                        HttpProviderSupport.client(builder, p.baseUrl(), p.timeoutSeconds()), p.apiKey()));
                case "anthropic" -> out.add(new AnthropicProvider(name,
                        HttpProviderSupport.client(builder, p.baseUrl(), p.timeoutSeconds()), p.apiKey()));
                case "mock" -> out.add(new MockProvider(name));
                default -> throw new IllegalStateException(
                        "provider '" + name + "' has unknown type '" + p.type() + "' (use openai, anthropic or mock)");
            }
        });
        return out;
    }

    @Bean
    UsageLedger usageLedger() {
        return new UsageLedger(System::currentTimeMillis);
    }

    @Bean
    Gateway gateway(GatewayProperties props, List<Provider> providers, UsageLedger ledger, MetricsObserver observer) {
        Map<String, List<Target>> routes = new LinkedHashMap<>();
        props.routes().forEach((alias, specs) -> routes.put(alias, specs.stream().map(Target::parse).toList()));
        Map<String, Pricing.Price> prices = new LinkedHashMap<>();
        props.prices().forEach((model, p) -> prices.put(model,
                new Pricing.Price(p.inputPerMillion(), p.outputPerMillion())));
        return new Gateway(providers, routes, new Pricing(prices), ledger,
                new ResponseCache(props.cache().maxEntries(), props.cache().ttlSeconds() * 1000L,
                        System::currentTimeMillis),
                observer, System::currentTimeMillis, System::nanoTime,
                props.breaker().failureThreshold(), props.breaker().openSeconds() * 1000L);
    }
}
