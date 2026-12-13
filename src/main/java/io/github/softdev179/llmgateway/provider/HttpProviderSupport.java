package io.github.softdev179.llmgateway.provider;

import io.github.softdev179.llmgateway.core.ProviderException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.function.Supplier;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** Shared HTTP plumbing for provider adapters: timeouts and error classification. */
public final class HttpProviderSupport {

    /** A RestClient with connect and read timeouts. Without a read timeout a hung provider holds a thread forever. */
    public static RestClient client(RestClient.Builder builder, String baseUrl, int timeoutSeconds) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        return builder.clone().baseUrl(baseUrl).requestFactory(factory).build();
    }

    /** Runs the call and turns transport and HTTP errors into classified ProviderExceptions. */
    static <T> T call(String provider, Supplier<T> call) {
        try {
            return call.get();
        } catch (RestClientResponseException e) {
            String body = e.getResponseBodyAsString();
            String detail = body.length() > 300 ? body.substring(0, 300) + "..." : body;
            throw ProviderException.fromStatus(provider, e.getStatusCode().value(),
                    "HTTP " + e.getStatusCode().value() + " " + detail, e);
        } catch (ResourceAccessException e) {
            // Timeouts, refused connections, DNS failures: no HTTP status at all.
            throw ProviderException.fromStatus(provider, 0, "unreachable: " + e.getMessage(), e);
        }
    }

    private HttpProviderSupport() {
    }
}
