package io.github.softdev179.llmgateway.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Exact-match response cache with LRU eviction and a time-to-live.
 *
 * <p>Only requests with temperature explicitly set to 0 are cached. With temperature above 0
 * (or unset, where providers default to about 1) the client expects varied answers, so a cached
 * reply would be wrong. The key is a SHA-256 hash of the route alias, the
 * PII-masked messages and the parameters, so two teams asking the identical question share the
 * answer. For per-tenant isolation, add the team to the key.
 *
 * <p>Exact match is deliberately conservative; a semantic (embedding-similarity) cache, as in
 * the ReguLens project, saves more calls but risks answering a different question.
 */
public final class ResponseCache {

    private record Entry(Chat.Response response, String provider, String model, long expiresAt) {
    }

    public record Hit(Chat.Response response, String provider, String model) {
    }

    private final int maxEntries;
    private final long ttlMillis;
    private final LongSupplier clockMillis;
    private final LinkedHashMap<String, Entry> entries;

    public ResponseCache(int maxEntries, long ttlMillis, LongSupplier clockMillis) {
        this.maxEntries = maxEntries;
        this.ttlMillis = ttlMillis;
        this.clockMillis = clockMillis;
        // accessOrder = true: iteration order is least-recently-used first, so eviction is LRU.
        this.entries = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Entry> eldest) {
                return size() > ResponseCache.this.maxEntries;
            }
        };
    }

    public static boolean cacheable(Chat.Request r) {
        return r.temperature() != null && r.temperature() == 0.0;
    }

    public static String key(String alias, Chat.Request r) {
        StringBuilder sb = new StringBuilder(alias).append('\u0000')
                .append(r.temperature()).append('\u0000').append(r.maxTokens());
        for (Chat.Message m : r.messages()) sb.append('\u0000').append(m.role()).append('\u0001').append(m.content());
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public synchronized Hit get(String key) {
        Entry e = entries.get(key);
        if (e == null) return null;
        if (clockMillis.getAsLong() >= e.expiresAt()) {
            entries.remove(key);
            return null;
        }
        return new Hit(e.response(), e.provider(), e.model());
    }

    public synchronized void put(String key, Chat.Response response, String provider, String model) {
        entries.put(key, new Entry(response, provider, model, clockMillis.getAsLong() + ttlMillis));
    }

    public synchronized int size() {
        return entries.size();
    }
}
