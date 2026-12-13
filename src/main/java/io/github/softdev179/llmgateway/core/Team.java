package io.github.softdev179.llmgateway.core;

import java.util.Set;

/**
 * A client of the gateway, identified by its API key.
 *
 * @param name              team name used in usage reports and metrics
 * @param requestsPerMinute token-bucket rate limit
 * @param dailyBudgetUsd    spend cap per UTC day; requests are refused once it's reached
 * @param allowedRoutes     route aliases this team may call (empty = all)
 */
public record Team(String name, int requestsPerMinute, double dailyBudgetUsd, Set<String> allowedRoutes) {

    public boolean mayUse(String route) {
        return allowedRoutes == null || allowedRoutes.isEmpty() || allowedRoutes.contains(route);
    }
}
