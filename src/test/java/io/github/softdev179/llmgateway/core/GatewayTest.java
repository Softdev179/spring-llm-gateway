package io.github.softdev179.llmgateway.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/** The whole pipeline with scripted providers and a fake clock: no HTTP, no Spring. */
class GatewayTest {

    final AtomicLong nowMs = new AtomicLong(1_767_225_600_000L);  // 2026-01-01T00:00Z
    final AtomicLong nowNs = new AtomicLong(0);
    final FakeProvider primary = new FakeProvider("primary");
    final FakeProvider backup = new FakeProvider("backup");
    final UsageLedger ledger = new UsageLedger(nowMs::get);
    final Pricing pricing = new Pricing(Map.of(
            "big-model", new Pricing.Price(5.0, 15.0),     // USD per million tokens
            "small-model", new Pricing.Price(0.5, 1.5)));
    final Team team = new Team("payments", 3, 1.00, Set.of());

    Gateway gateway(int breakerThreshold) {
        return new Gateway(List.of(primary, backup),
                Map.of("default", List.of(new Target("primary", "big-model"), new Target("backup", "small-model"))),
                pricing, ledger, new ResponseCache(100, 60_000, nowMs::get), null, nowMs::get, nowNs::get,
                breakerThreshold, 30_000);
    }

    static Chat.Request ask(String text, Double temperature) {
        return new Chat.Request("default", List.of(new Chat.Message("user", text)), temperature, 100, null);
    }

    @Test
    void servesFromPrimaryAndReturnsTheAlias() {
        primary.replies("hello", 1000, 200);
        Gateway.Result r = gateway(3).handle(team, ask("hi", 0.7));
        assertEquals("primary", r.servedBy().provider());
        assertEquals("default", r.response().model());               // client sees the alias
        assertEquals("big-model", primary.received.get(0).model());  // provider got its own model id
        assertEquals(1000 * 5.0 / 1e6 + 200 * 15.0 / 1e6, r.costUsd(), 1e-12);
        assertEquals(r.costUsd(), ledger.spentTodayUsd("payments"), 1e-12);
    }

    @Test
    void fallsBackOnServerErrorAndRateLimit() {
        primary.fails(503);
        backup.replies("from backup", 10, 5);
        Gateway.Result r = gateway(3).handle(team, ask("hi", null));
        assertEquals("backup", r.servedBy().provider());
        assertEquals(2, r.attempts().size());
        assertEquals("error_503", r.attempts().get(0).outcome());

        primary.fails(429);
        backup.replies("again", 10, 5);
        assertEquals("backup", gateway(3).handle(team, ask("hi", null)).servedBy().provider());

        primary.fails(401);   // our key for that provider is wrong: not the client's fault, try the next
        backup.replies("third", 10, 5);
        assertEquals("backup", gateway(3).handle(team, ask("hi", null)).servedBy().provider());
    }

    @Test
    void clientErrorIsReturnedWithoutTryingOtherProviders() {
        primary.fails(400);
        GatewayException e = assertThrows(GatewayException.class, () -> gateway(3).handle(team, ask("hi", null)));
        assertEquals(400, e.status());
        assertEquals("upstream_rejected", e.type());
        assertTrue(backup.received.isEmpty());
    }

    @Test
    void allProvidersDownGives503() {
        primary.fails(500);
        backup.fails(502);
        GatewayException e = assertThrows(GatewayException.class, () -> gateway(3).handle(team, ask("hi", null)));
        assertEquals(503, e.status());
        assertTrue(e.getMessage().contains("primary:big-model -> error_500"));
    }

    @Test
    void circuitOpensThenRecoversThroughHalfOpen() {
        Gateway g = gateway(2);
        Team relaxed = new Team("ops", 100, 100.0, Set.of());
        primary.fails(500).fails(500);
        backup.replies("b1", 1, 1).replies("b2", 1, 1).replies("b3", 1, 1);
        g.handle(relaxed, ask("1", null));
        g.handle(relaxed, ask("2", null));                             // second failure opens the circuit
        assertEquals(CircuitBreaker.State.OPEN, g.breakerStates().get("primary"));

        Gateway.Result r = g.handle(relaxed, ask("3", null));          // primary skipped, not called
        assertEquals("circuit_open", r.attempts().get(0).outcome());
        assertEquals(2, primary.received.size());

        nowMs.addAndGet(30_000);                                       // cool-down passes
        assertEquals(CircuitBreaker.State.HALF_OPEN, g.breakerStates().get("primary"));
        primary.replies("recovered", 1, 1);
        assertEquals("primary", g.handle(relaxed, ask("4", null)).servedBy().provider());
        assertEquals(CircuitBreaker.State.CLOSED, g.breakerStates().get("primary"));
    }

    @Test
    void rateLimitGives429WithRetryAfter() {
        Gateway g = gateway(3);
        for (int i = 0; i < 3; i++) primary.replies("ok", 1, 1);
        for (int i = 0; i < 3; i++) g.handle(team, ask("q" + i, null));  // burst of 3 allowed
        GatewayException e = assertThrows(GatewayException.class, () -> g.handle(team, ask("q4", null)));
        assertEquals(429, e.status());
        assertEquals(Integer.valueOf(20), e.retryAfterSeconds());                        // 3/minute = one token per 20 s
        nowNs.addAndGet(20_000_000_000L);
        primary.replies("ok", 1, 1);
        g.handle(team, ask("q5", null));                                // refilled
    }

    @Test
    void budgetIsEnforcedBeforeCalling() {
        Team tiny = new Team("tiny", 100, 0.002, Set.of());
        primary.replies("ok", 200, 100);                                // costs 0.0025 > budget
        gateway(3).handle(tiny, new Chat.Request("default", List.of(new Chat.Message("user", "x")), null, 10, null));
        GatewayException e = assertThrows(GatewayException.class, () -> gateway(3).handle(tiny, ask("again", null)));
        assertEquals("budget_exceeded", e.type());
        assertEquals(1, primary.received.size());                       // second request never sent
    }

    @Test
    void piiIsMaskedBeforeLeavingTheGateway() {
        primary.replies("ok", 1, 1);
        Gateway.Result r = gateway(3).handle(team, ask("PAN ABCDE1234F, card 4111 1111 1111 1111, mail a@b.co", null));
        String sent = primary.received.get(0).messages().get(0).content();
        assertEquals("PAN <PAN>, card <CARD>, mail <EMAIL>", sent);
        assertEquals(Map.of("PAN", 1, "CARD", 1, "EMAIL", 1), r.piiMasked());
    }

    @Test
    void onlyTemperatureZeroIsCached() {
        Gateway g = gateway(3);
        Team relaxed = new Team("ops", 100, 100.0, Set.of());
        primary.replies("deterministic", 10, 10);
        g.handle(relaxed, ask("same", 0.0));
        Gateway.Result second = g.handle(relaxed, ask("same", 0.0));
        assertTrue(second.cached());
        assertEquals(0.0, second.costUsd(), 0.0);
        assertEquals(1, primary.received.size());

        primary.replies("creative", 10, 10).replies("creative 2", 10, 10);
        g.handle(relaxed, ask("same", 0.9));
        assertFalse(g.handle(relaxed, ask("same", 0.9)).cached());
    }

    @Test
    void validationAndRouting() {
        Gateway g = gateway(3);
        assertEquals(404, assertThrows(GatewayException.class, () -> g.handle(team,
                new Chat.Request("gpt-9", List.of(new Chat.Message("user", "x")), null, null, null))).status());
        assertEquals(400, assertThrows(GatewayException.class, () -> g.handle(team,
                new Chat.Request("default", List.of(), null, null, null))).status());
        assertEquals(400, assertThrows(GatewayException.class, () -> g.handle(team,
                new Chat.Request("default", List.of(new Chat.Message("user", "x")), null, null, true))).status());
        Team restricted = new Team("intern", 10, 1.0, Set.of("cheap"));
        assertEquals(403, assertThrows(GatewayException.class, () -> g.handle(restricted, ask("x", null))).status());
        assertThrows(IllegalArgumentException.class, () -> new Gateway(List.of(primary),
                Map.of("r", List.of(new Target("nope", "m"))), pricing, ledger,
                new ResponseCache(1, 1, nowMs::get), null, nowMs::get, nowNs::get, 3, 1000));
    }

    @Test
    void piiRulesAndLuhn() {
        assertEquals("<AADHAAR>", PiiMasker.mask("2345 6789 0123").text());
        assertEquals("<PHONE>", PiiMasker.mask("+91 9876543210").text());
        assertEquals("<IFSC>", PiiMasker.mask("HDFC0001234").text());
        assertEquals("<ACCOUNT>", PiiMasker.mask("123456789012345").text());
        assertEquals("Pay Rs 10,000 within 3 days", PiiMasker.mask("Pay Rs 10,000 within 3 days").text());
        assertTrue(PiiMasker.luhn("4111111111111111"));
        assertFalse(PiiMasker.luhn("4111111111111112"));
        assertNull(new ResponseCache(1, 1000, nowMs::get).get("missing"));
        assertEquals(new Target("openai", "gpt-4o-mini"), Target.parse("openai:gpt-4o-mini"));
        assertThrows(IllegalArgumentException.class, () -> Target.parse("no-colon"));
    }
}
