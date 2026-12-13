package io.github.softdev179.llmgateway.core;

/**
 * An error returned to the client in OpenAI's error format, with the right HTTP status.
 * {@code retryAfterSeconds} becomes a Retry-After header for 429 responses.
 */
public class GatewayException extends RuntimeException {

    private final int status;
    private final String type;
    private final Integer retryAfterSeconds;

    public GatewayException(int status, String type, String message, Integer retryAfterSeconds) {
        super(message);
        this.status = status;
        this.type = type;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public static GatewayException badRequest(String msg) {
        return new GatewayException(400, "invalid_request_error", msg, null);
    }

    public static GatewayException unauthorized(String msg) {
        return new GatewayException(401, "authentication_error", msg, null);
    }

    public static GatewayException forbidden(String msg) {
        return new GatewayException(403, "permission_error", msg, null);
    }

    public static GatewayException rateLimited(String msg, int retryAfter) {
        return new GatewayException(429, "rate_limit_error", msg, retryAfter);
    }

    public static GatewayException budgetExceeded(String msg) {
        return new GatewayException(429, "budget_exceeded", msg, null);
    }

    public static GatewayException unavailable(String msg) {
        return new GatewayException(503, "upstream_unavailable", msg, 5);
    }

    public int status() {
        return status;
    }

    public String type() {
        return type;
    }

    public Integer retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
