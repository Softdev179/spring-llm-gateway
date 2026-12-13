package io.github.softdev179.llmgateway.web;

import io.github.softdev179.llmgateway.core.Chat;
import io.github.softdev179.llmgateway.core.CircuitBreaker;
import io.github.softdev179.llmgateway.core.Gateway;
import io.github.softdev179.llmgateway.core.Team;
import io.github.softdev179.llmgateway.core.UsageLedger;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * OpenAI-compatible endpoints. Point any OpenAI SDK at http://gateway/v1 with a team API key
 * and use a route alias as the model name.
 */
@RestController
public class ChatController {

    private final Gateway gateway;
    private final TeamDirectory teams;
    private final UsageLedger ledger;

    public ChatController(Gateway gateway, TeamDirectory teams, UsageLedger ledger) {
        this.gateway = gateway;
        this.teams = teams;
        this.ledger = ledger;
    }

    @PostMapping("/v1/chat/completions")
    public ResponseEntity<Chat.Response> chat(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String auth,
                                              @RequestBody Chat.Request request) {
        Team team = teams.authenticate(auth);
        Gateway.Result r = gateway.handle(team, request);
        // Gateway details go in headers so the body stays exactly OpenAI-shaped.
        return ResponseEntity.ok()
                .header("X-Gateway-Provider", r.servedBy().provider())
                .header("X-Gateway-Upstream-Model", r.servedBy().model())
                .header("X-Gateway-Cache", r.cached() ? "HIT" : "MISS")
                .header("X-Gateway-Cost-Usd", String.format("%.6f", r.costUsd()))
                .header("X-Gateway-Attempts", String.join(", ",
                        r.attempts().stream().map(a -> a.target() + "=" + a.outcome()).toList()))
                .header("X-Gateway-Pii-Masked", r.piiMasked().toString())
                .body(r.response());
    }

    /** Route aliases this team may call, in OpenAI's model-list format. */
    @GetMapping("/v1/models")
    public Map<String, Object> models(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String auth) {
        Team team = teams.authenticate(auth);
        List<Map<String, Object>> data = gateway.routes().keySet().stream().sorted().filter(team::mayUse)
                .map(alias -> Map.<String, Object>of("id", alias, "object", "model", "owned_by", "gateway"))
                .toList();
        return Map.of("object", "list", "data", data);
    }

    /** Today's usage for the calling team. */
    @GetMapping("/v1/usage")
    public Map<String, Object> usage(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String auth) {
        Team team = teams.authenticate(auth);
        UsageLedger.Totals t = ledger.today(List.of(team.name())).get(team.name());
        return Map.of("team", team.name(), "date", ledger.today().toString(), "requests", t.requests(),
                "prompt_tokens", t.promptTokens(), "completion_tokens", t.completionTokens(),
                "cost_usd", t.costUsd(), "daily_budget_usd", team.dailyBudgetUsd());
    }

    /** Routes and circuit-breaker state: what operators look at during an incident. */
    @GetMapping("/v1/status")
    public Map<String, Object> status(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String auth) {
        teams.authenticate(auth);
        Map<String, CircuitBreaker.State> breakers = gateway.breakerStates();
        Map<String, List<String>> routes = new java.util.TreeMap<>();
        gateway.routes().forEach((k, v) -> routes.put(k, v.stream().map(Object::toString).toList()));
        return Map.of("routes", routes, "circuit_breakers", new java.util.TreeMap<>(breakers));
    }
}
