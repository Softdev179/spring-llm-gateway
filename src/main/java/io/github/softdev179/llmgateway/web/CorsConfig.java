package io.github.softdev179.llmgateway.web;

import java.util.Arrays;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Lets the browser demo call the gateway from another origin. The X-Gateway-* headers carry
 * which provider served the request, attempts, cost and cache status; browsers hide response
 * headers from JavaScript unless they are listed in Access-Control-Expose-Headers.
 */
@Configuration
public class CorsConfig implements WebMvcConfigurer {

    static final String[] EXPOSED = {
        "X-Gateway-Provider", "X-Gateway-Upstream-Model", "X-Gateway-Cache", "X-Gateway-Cost-Usd",
        "X-Gateway-Attempts", "X-Gateway-Pii-Masked", "X-Request-Id", "Retry-After"};

    private final String[] origins;

    public CorsConfig(@Value("${gateway.cors-origins:*}") String origins) {
        this.origins = Arrays.stream(origins.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .toArray(String[]::new);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/v1/**")
                .allowedOriginPatterns(origins)
                .allowedMethods("GET", "POST", "OPTIONS")
                .allowedHeaders("Authorization", "Content-Type", "X-Request-Id")
                .exposedHeaders(EXPOSED)
                .maxAge(3600);
        registry.addMapping("/actuator/health/**").allowedOriginPatterns(origins).allowedMethods("GET");
    }
}
