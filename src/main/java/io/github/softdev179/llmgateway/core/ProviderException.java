package io.github.softdev179.llmgateway.core;

/**
 * A failed call to an upstream provider.
 *
 * <p>{@code retryable} decides whether the gateway tries the next target in the route.
 * Timeouts, connection errors, 429 and 5xx are the provider's problem, and 401/403 mean the
 * gateway's own credentials for that provider are wrong: another provider may succeed.
 * Other 4xx (bad request, context too long, content refused) would fail on any provider, so
 * they're returned to the client instead of burning through fallbacks.
 */
public class ProviderException extends RuntimeException {

    private final String provider;
    private final int status;
    private final boolean retryable;

    public ProviderException(String provider, int status, boolean retryable, String message, Throwable cause) {
        super(message, cause);
        this.provider = provider;
        this.status = status;
        this.retryable = retryable;
    }

    /** Classify an HTTP status from an upstream API. 0 means no response (timeout, connection refused). */
    public static ProviderException fromStatus(String provider, int status, String message, Throwable cause) {
        boolean retryable = status == 0 || status == 401 || status == 403 || status == 408 || status == 429
                || status >= 500;
        return new ProviderException(provider, status, retryable, message, cause);
    }

    public String provider() {
        return provider;
    }

    public int status() {
        return status;
    }

    public boolean retryable() {
        return retryable;
    }
}
