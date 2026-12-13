package io.github.softdev179.llmgateway.web;

import io.github.softdev179.llmgateway.core.Gateway;
import io.github.softdev179.llmgateway.core.GatewayException;
import io.github.softdev179.llmgateway.core.Team;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Turns gateway events into Micrometer metrics and one structured log line per request.
 * Prompt and completion text are never logged: only ids, routes, token counts and cost.
 */
@Component
public class MetricsObserver implements Gateway.Observer {

    private static final Logger log = LoggerFactory.getLogger("gateway.access");
    private final MeterRegistry registry;

    public MetricsObserver(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void onResult(Team team, Gateway.Result r) {
        String provider = r.servedBy().provider();
        Counter.builder("gateway.requests").tag("team", team.name()).tag("route", r.route())
                .tag("provider", provider).tag("cache", r.cached() ? "hit" : "miss").tag("outcome", "ok")
                .register(registry).increment();
        var usage = r.response().usage();
        if (usage != null && !r.cached()) {
            Counter.builder("gateway.tokens").tag("team", team.name()).tag("provider", provider).tag("kind", "prompt")
                    .register(registry).increment(usage.promptTokens());
            Counter.builder("gateway.tokens").tag("team", team.name()).tag("provider", provider).tag("kind", "completion")
                    .register(registry).increment(usage.completionTokens());
        }
        Counter.builder("gateway.cost.usd").tag("team", team.name()).register(registry).increment(r.costUsd());
        if (!r.piiMasked().isEmpty()) {
            Counter.builder("gateway.pii.masked").tag("team", team.name()).register(registry)
                    .increment(r.piiMasked().values().stream().mapToInt(Integer::intValue).sum());
        }
        log.info("team={} route={} served_by={} cache={} attempts={} tokens={} cost_usd={} pii={} latency_ms={}",
                team.name(), r.route(), r.servedBy(), r.cached() ? "hit" : "miss", r.attempts().size(),
                usage == null ? 0 : usage.totalTokens(), String.format("%.6f", r.costUsd()), r.piiMasked(),
                r.latencyMs());
    }

    @Override
    public void onAttempt(Team team, Gateway.Attempt a) {
        Timer.builder("gateway.upstream.latency").tag("provider", a.target().provider()).tag("outcome", a.outcome())
                .publishPercentiles(0.5, 0.95, 0.99).register(registry).record(a.latencyMs(), TimeUnit.MILLISECONDS);
    }

    @Override
    public void onRejected(Team team, String route, GatewayException e) {
        Counter.builder("gateway.requests").tag("team", team.name()).tag("route", String.valueOf(route))
                .tag("provider", "none").tag("cache", "miss").tag("outcome", e.type())
                .register(registry).increment();
        log.warn("team={} route={} rejected status={} type={} reason={}", team.name(), route, e.status(), e.type(),
                e.getMessage());
    }
}
