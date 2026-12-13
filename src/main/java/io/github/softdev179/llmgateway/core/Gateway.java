package io.github.softdev179.llmgateway.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * The request pipeline, free of Spring and HTTP so every rule is unit-testable:
 *
 * <ol>
 *   <li>validate the request and check the team may use the route</li>
 *   <li>rate limit (token bucket per team)</li>
 *   <li>budget check (today's spend + worst-case estimate must fit the daily budget)</li>
 *   <li>mask PII in every message</li>
 *   <li>exact-match cache lookup (temperature 0 only)</li>
 *   <li>try each target in the route in order, skipping providers whose circuit is open,
 *       falling through on retryable errors and stopping on client errors</li>
 *   <li>price the call, record usage, cache the answer</li>
 * </ol>
 */
public final class Gateway {

    /** One upstream try, for logs, response headers and tests. */
    public record Attempt(Target target, String outcome, long latencyMs) {
    }

    public record Result(Chat.Response response, String route, Target servedBy, boolean cached, double costUsd,
                         List<Attempt> attempts, Map<String, Integer> piiMasked, long latencyMs) {
    }

    /** Hook for metrics and logging, so the core doesn't depend on Micrometer. */
    public interface Observer {
        default void onResult(Team team, Result result) {
        }

        default void onAttempt(Team team, Attempt attempt) {
        }

        default void onRejected(Team team, String route, GatewayException e) {
        }
    }

    private final Map<String, Provider> providers;
    private final Map<String, List<Target>> routes;
    private final Pricing pricing;
    private final UsageLedger ledger;
    private final ResponseCache cache;
    private final Observer observer;
    private final LongSupplier clockMillis;
    private final LongSupplier clockNanos;
    private final int breakerThreshold;
    private final long breakerOpenMillis;
    private final Map<String, CircuitBreaker> breakers = new ConcurrentHashMap<>();
    private final Map<String, TokenBucket> buckets = new ConcurrentHashMap<>();

    public Gateway(List<Provider> providerList, Map<String, List<Target>> routes, Pricing pricing, UsageLedger ledger,
                   ResponseCache cache, Observer observer, LongSupplier clockMillis, LongSupplier clockNanos,
                   int breakerThreshold, long breakerOpenMillis) {
        this.providers = new HashMap<>();
        for (Provider p : providerList) providers.put(p.name(), p);
        // Fail at startup, not on the first request, if a route names a provider that doesn't exist.
        routes.forEach((alias, targets) -> {
            if (targets.isEmpty()) throw new IllegalArgumentException("route '" + alias + "' has no targets");
            for (Target t : targets) {
                if (!providers.containsKey(t.provider())) {
                    throw new IllegalArgumentException("route '" + alias + "' uses unknown provider '" + t.provider() + "'");
                }
            }
        });
        this.routes = Map.copyOf(routes);
        this.pricing = pricing;
        this.ledger = ledger;
        this.cache = cache;
        this.observer = observer == null ? new Observer() { } : observer;
        this.clockMillis = clockMillis;
        this.clockNanos = clockNanos;
        this.breakerThreshold = breakerThreshold;
        this.breakerOpenMillis = breakerOpenMillis;
    }

    public Result handle(Team team, Chat.Request request) {
        // Only known aliases are reported: a client-supplied name used as a metric tag would let
        // anyone create unbounded metric series.
        String route = request != null && routes.containsKey(request.model()) ? request.model() : "unknown";
        try {
            return doHandle(team, request);
        } catch (GatewayException e) {
            observer.onRejected(team, route, e);
            throw e;
        }
    }

    private Result doHandle(Team team, Chat.Request request) {
        long start = clockNanos.getAsLong();
        if (request == null) throw GatewayException.badRequest("request body is required");
        request.validate();
        String route = request.model();
        List<Target> targets = routes.get(route);
        if (targets == null) {
            throw new GatewayException(404, "model_not_found", "unknown model '" + route + "'; available: "
                    + String.join(", ", routes.keySet()), null);
        }
        if (!team.mayUse(route)) throw GatewayException.forbidden("team '" + team.name() + "' may not use '" + route + "'");

        TokenBucket bucket = buckets.computeIfAbsent(team.name(),
                k -> TokenBucket.perMinute(team.requestsPerMinute(), clockNanos));
        if (!bucket.tryAcquire()) {
            int wait = Math.max(1, bucket.secondsUntilAvailable());
            throw GatewayException.rateLimited("rate limit of " + team.requestsPerMinute()
                    + " requests/minute exceeded for team '" + team.name() + "'", wait);
        }

        double spent = ledger.spentTodayUsd(team.name());
        double estimate = pricing.estimateUsd(targets.get(0).model(), request);
        if (spent + estimate > team.dailyBudgetUsd()) {
            throw GatewayException.budgetExceeded(String.format(
                    "daily budget of $%.2f reached for team '%s' (spent $%.4f, this request up to $%.4f)",
                    team.dailyBudgetUsd(), team.name(), spent, estimate));
        }

        // Mask PII before anything is cached, logged or sent upstream.
        Map<String, Integer> pii = new HashMap<>();
        List<Chat.Message> masked = new ArrayList<>(request.messages().size());
        for (Chat.Message m : request.messages()) {
            PiiMasker.Result r = PiiMasker.mask(m.content());
            r.counts().forEach((k, v) -> pii.merge(k, v, Integer::sum));
            masked.add(new Chat.Message(m.role(), r.text()));
        }
        Chat.Request safe = request.withMessages(masked);

        String cacheKey = ResponseCache.cacheable(safe) ? ResponseCache.key(route, safe) : null;
        if (cacheKey != null) {
            ResponseCache.Hit hit = cache.get(cacheKey);
            if (hit != null) {
                ledger.record(team.name(), Chat.Usage.of(0, 0), 0.0);  // count the request, no tokens billed
                Result r = new Result(hit.response(), route, new Target(hit.provider(), hit.model()), true, 0.0,
                        List.of(), pii, elapsedMs(start));
                observer.onResult(team, r);
                return r;
            }
        }

        List<Attempt> attempts = new ArrayList<>();
        for (Target target : targets) {
            CircuitBreaker breaker = breakers.computeIfAbsent(target.provider(),
                    k -> new CircuitBreaker(breakerThreshold, breakerOpenMillis, clockMillis));
            if (!breaker.tryAcquire()) {
                record(team, attempts, new Attempt(target, "circuit_open", 0));
                continue;
            }
            long t0 = clockNanos.getAsLong();
            try {
                Chat.Response resp = providers.get(target.provider()).complete(safe.withModel(target.model()));
                breaker.onSuccess();
                record(team, attempts, new Attempt(target, "ok", elapsedMs(t0)));
                double cost = pricing.costUsd(target.model(), resp.usage());
                ledger.record(team.name(), resp.usage(), cost);
                // Clients asked for the alias; tell them the alias back (the real model is in a header).
                Chat.Response out = new Chat.Response(resp.id(), "chat.completion", resp.created(), route,
                        resp.choices(), resp.usage());
                if (cacheKey != null) cache.put(cacheKey, out, target.provider(), target.model());
                Result r = new Result(out, route, target, false, cost, List.copyOf(attempts), pii, elapsedMs(start));
                observer.onResult(team, r);
                return r;
            } catch (ProviderException e) {
                breaker.onFailure();
                record(team, attempts, new Attempt(target, "error_" + e.status(), elapsedMs(t0)));
                if (!e.retryable()) {
                    // The request itself is the problem: another provider would refuse it too.
                    throw new GatewayException(e.status() >= 400 && e.status() < 500 ? e.status() : 400,
                            "upstream_rejected", target.provider() + " rejected the request: " + e.getMessage(), null);
                }
            } catch (RuntimeException e) {
                // Unexpected bug or parsing failure in an adapter: treat like an outage and fall through.
                breaker.onFailure();
                record(team, attempts, new Attempt(target, "error_" + e.getClass().getSimpleName(), elapsedMs(t0)));
            }
        }
        throw GatewayException.unavailable("all providers for '" + route + "' failed: " + summary(attempts));
    }

    public Map<String, CircuitBreaker.State> breakerStates() {
        Map<String, CircuitBreaker.State> out = new HashMap<>();
        for (String p : providers.keySet()) {
            CircuitBreaker b = breakers.get(p);
            out.put(p, b == null ? CircuitBreaker.State.CLOSED : b.state());
        }
        return out;
    }

    public Map<String, List<Target>> routes() {
        return routes;
    }

    private void record(Team team, List<Attempt> attempts, Attempt a) {
        attempts.add(a);
        observer.onAttempt(team, a);
    }

    private long elapsedMs(long startNanos) {
        return (clockNanos.getAsLong() - startNanos) / 1_000_000;
    }

    private static String summary(List<Attempt> attempts) {
        StringBuilder sb = new StringBuilder();
        for (Attempt a : attempts) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(a.target()).append(" -> ").append(a.outcome());
        }
        return sb.toString();
    }
}
