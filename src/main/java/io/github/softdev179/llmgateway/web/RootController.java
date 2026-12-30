package io.github.softdev179.llmgateway.web;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** What a person sees when they open the service's bare URL: what it is and where to go. */
@RestController
public class RootController {

    private final String demoUrl;

    public RootController(@Value("${DEMO_URL:https://ai-portfolio-spx6.onrender.com}") String demoUrl) {
        this.demoUrl = demoUrl;
    }

    @GetMapping("/")
    public Map<String, Object> root() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("service", "spring-llm-gateway");
        out.put("what", "OpenAI-compatible LLM gateway: per-team keys, route aliases with provider fallback, "
                + "circuit breakers, rate limits, daily budgets, PII masking and cost tracking.");
        out.put("try_it", demoUrl + "/#gateway");
        out.put("source", "https://github.com/Softdev179/spring-llm-gateway");
        out.put("endpoints", Map.of(
                "POST /v1/chat/completions", "chat, OpenAI format (Authorization: Bearer <team key>)",
                "GET /v1/usage", "today's usage and budget for the calling team",
                "GET /v1/status", "routes and circuit breaker states",
                "GET /actuator/health", "liveness"));
        return out;
    }
}
