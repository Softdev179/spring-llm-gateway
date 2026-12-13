package io.github.softdev179.llmgateway.web;

import io.github.softdev179.llmgateway.config.GatewayProperties;
import io.github.softdev179.llmgateway.core.GatewayException;
import io.github.softdev179.llmgateway.core.Team;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Maps API keys to teams. Keys are held only as SHA-256 hashes, so a heap dump or a debug log
 * of this map doesn't reveal them, and lookups compare hashes rather than the raw secret.
 * Clients send the key the OpenAI way: {@code Authorization: Bearer <key>}.
 */
@Component
public class TeamDirectory {

    private final Map<String, Team> byKeyHash = new HashMap<>();
    private final List<String> teamNames;

    public TeamDirectory(GatewayProperties props) {
        if (props.teams() == null || props.teams().isEmpty()) {
            throw new IllegalStateException("gateway.teams is empty: configure at least one team and API key");
        }
        for (GatewayProperties.TeamConfig t : props.teams()) {
            if (t.apiKey() == null || t.apiKey().length() < 16) {
                throw new IllegalStateException("team '" + t.name() + "' needs an API key of at least 16 characters");
            }
            Team team = new Team(t.name(), t.requestsPerMinute(), t.dailyBudgetUsd(),
                    t.allowedRoutes() == null ? Set.of() : Set.copyOf(t.allowedRoutes()));
            if (byKeyHash.put(sha256(t.apiKey()), team) != null) {
                throw new IllegalStateException("two teams share the same API key");
            }
        }
        this.teamNames = props.teams().stream().map(GatewayProperties.TeamConfig::name).sorted().toList();
    }

    public Team authenticate(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith("Bearer ")) {
            throw GatewayException.unauthorized("missing 'Authorization: Bearer <api key>' header");
        }
        Team team = byKeyHash.get(sha256(authorizationHeader.substring(7).trim()));
        if (team == null) throw GatewayException.unauthorized("invalid API key");
        return team;
    }

    public List<String> teamNames() {
        return teamNames;
    }

    static String sha256(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
