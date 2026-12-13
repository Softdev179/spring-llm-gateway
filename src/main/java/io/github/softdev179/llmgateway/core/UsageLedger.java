package io.github.softdev179.llmgateway.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Per-team, per-day usage: requests, tokens and cost. Used for budget enforcement and for
 * the /v1/usage report (chargeback to teams). Days are UTC.
 *
 * <p>In memory, so it resets on restart and isn't shared between gateway instances.
 * Production would write to Redis (atomic INCRBYFLOAT per team-day) or a database.
 */
public final class UsageLedger {

    public record Totals(long requests, long promptTokens, long completionTokens, double costUsd) {
        Totals add(Chat.Usage u, double cost) {
            return new Totals(requests + 1, promptTokens + u.promptTokens(), completionTokens + u.completionTokens(),
                    costUsd + cost);
        }
    }

    private static final Totals ZERO = new Totals(0, 0, 0, 0.0);
    private final ConcurrentHashMap<String, Totals> byTeamDay = new ConcurrentHashMap<>();
    private final LongSupplier clockMillis;

    public UsageLedger(LongSupplier clockMillis) {
        this.clockMillis = clockMillis;
    }

    public void record(String team, Chat.Usage usage, double costUsd) {
        if (usage == null) usage = Chat.Usage.of(0, 0);
        Chat.Usage u = usage;
        byTeamDay.merge(key(team, today()), ZERO.add(u, costUsd), (a, b) -> new Totals(
                a.requests() + b.requests(), a.promptTokens() + b.promptTokens(),
                a.completionTokens() + b.completionTokens(), a.costUsd() + b.costUsd()));
    }

    public double spentTodayUsd(String team) {
        return byTeamDay.getOrDefault(key(team, today()), ZERO).costUsd();
    }

    /** Today's totals for every team, sorted by team name. */
    public Map<String, Totals> today(Iterable<String> teams) {
        Map<String, Totals> out = new TreeMap<>();
        for (String t : teams) out.put(t, byTeamDay.getOrDefault(key(t, today()), ZERO));
        return out;
    }

    public LocalDate today() {
        return Instant.ofEpochMilli(clockMillis.getAsLong()).atZone(ZoneOffset.UTC).toLocalDate();
    }

    private static String key(String team, LocalDate day) {
        return team + "|" + day;
    }
}
