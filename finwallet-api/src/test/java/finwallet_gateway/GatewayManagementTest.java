package finwallet_gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import finwallet_api.common.observability.ManagementToken;
import finwallet_api.common.observability.TechnicalMetrics;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import org.junit.jupiter.api.Test;

class GatewayManagementTest {
    private static final String TOKEN = "synthetic-gateway-metrics-only-56789";

    @Test
    void requiresTokenAndSeparatesLivenessFromReadiness() throws Exception {
        var gateway = mock(GatewayServer.class);
        var registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        try (var management = new GatewayManagement(0, new ManagementToken(TOKEN), null, gateway, registry);
             var client = HttpClient.newHttpClient()) {
            management.start();
            assertThat(get(client, management, "/metrics", null).statusCode()).isEqualTo(403);
            assertThat(get(client, management, "/metrics", "incorrect").statusCode()).isEqualTo(403);
            assertThat(get(client, management, "/actuator/env", TOKEN).statusCode()).isEqualTo(404);
            assertThat(get(client, management, "/health/live", TOKEN).statusCode()).isEqualTo(200);
            assertThat(get(client, management, "/health/ready", TOKEN).statusCode()).isEqualTo(503);
            when(gateway.ready()).thenReturn(true);
            assertThat(get(client, management, "/health/ready", TOKEN).statusCode()).isEqualTo(200);

            TechnicalMetrics.gatewayRequest(registry, TechnicalMetrics.Operation.callback,
                    System.nanoTime(), null, new HttpTimeoutException("synthetic-provider-canary"));
            TechnicalMetrics.gatewayRequest(registry, TechnicalMetrics.Operation.callback,
                    System.nanoTime(), 204, null);
            var response = get(client, management, "/metrics", TOKEN);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).contains("finwallet_gateway_request_seconds_bucket",
                            "finwallet_gateway_request_seconds_count", "result=\"read_timeout\"", "result=\"2xx\"")
                    .doesNotContain(TOKEN, "synthetic-provider-canary");
        } finally {
            registry.close();
        }
    }

    private static HttpResponse<String> get(HttpClient client, GatewayManagement management, String path, String token)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + management.port() + path)).GET();
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
