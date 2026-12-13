package finwallet_api.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.availability.AvailabilityChangeEvent;
import org.springframework.boot.availability.ReadinessState;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0", "finwallet.management.token=synthetic-metrics-test-only-Z012345",
        "finwallet.local-readiness-enabled=true"
})
class ManagementIntegrationTest {
    private static final String TOKEN = "synthetic-metrics-test-only-Z012345";
    @Autowired ApplicationContext context;
    @LocalServerPort int appPort;
    @LocalManagementPort int managementPort;

    @Test
    void isolatesManagementAndPreservesApplicationAuthentication() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            for (String path : new String[]{"/actuator/health", "/actuator/prometheus"}) {
                assertThat(get(client, appPort, path, TOKEN).statusCode()).isEqualTo(403);
                assertThat(get(client, managementPort, path, null).statusCode()).isEqualTo(403);
            }
            for (String path : new String[]{"/actuator", "/actuator/env", "/actuator/configprops",
                    "/actuator/heapdump", "/actuator/threaddump", "/actuator/loggers", "/actuator/shutdown",
                    "/actuator/metrics"}) {
                assertThat(get(client, managementPort, path, TOKEN).statusCode()).isEqualTo(403);
            }
            assertThat(get(client, appPort, "/api/wallets/me", null).statusCode()).isEqualTo(401);
            assertThat(get(client, managementPort, "/actuator/health/liveness", TOKEN).body())
                    .isEqualTo("{\"status\":\"UP\"}");
            assertThat(get(client, managementPort, "/actuator/health/readiness", TOKEN).body())
                    .isEqualTo("{\"status\":\"UP\"}");
            assertThat(get(client, appPort, "/health/ready", null).statusCode()).isEqualTo(200);
            AvailabilityChangeEvent.publish(context, ReadinessState.REFUSING_TRAFFIC);
            try {
                assertThat(get(client, appPort, "/health/ready", null).statusCode()).isEqualTo(503);
                assertThat(get(client, managementPort, "/actuator/health/readiness", TOKEN).statusCode())
                        .isEqualTo(503);
                assertThat(get(client, managementPort, "/actuator/health/liveness", TOKEN).statusCode())
                        .isEqualTo(200);
            } finally {
                AvailabilityChangeEvent.publish(context, ReadinessState.ACCEPTING_TRAFFIC);
            }
        }
    }

    @Test
    void exportsFrameworkMetersWithoutRequestCanaries() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            for (int i = 0; i < 4; i++) {
                assertThat(get(client, appPort, "/api/wallets/synthetic-identifier-" + i
                        + "?email=synthetic-metrics-canary@example.test", null).statusCode()).isEqualTo(401);
            }
            String email = "metrics-" + UUID.randomUUID() + "@example.test";
            assertThat(post(client, "/api/auth/register", """
                    {"email":"%s","password":"Synthetic-application-only","fullName":"Metrics Fixture"}
                    """.formatted(email)).statusCode()).isEqualTo(201);
            String login = post(client, "/api/auth/login", """
                    {"email":"%s","password":"Synthetic-application-only"}
                    """.formatted(email)).body();
            String access = JsonMapper.builder().build().readTree(login).path("accessToken").asString();
            for (int i = 0; i < 4; i++) {
                assertThat(get(client, appPort, "/api/funding/synthetic-funding-" + i, access)
                        .statusCode()).isEqualTo(404);
            }
            get(client, appPort, "/health/ready", null);
            var scrape = get(client, managementPort, "/actuator/prometheus", TOKEN);
            assertThat(scrape.statusCode()).isEqualTo(200);
            assertThat(scrape.body())
                    .contains("http_server_requests_seconds_count", "http_server_requests_seconds_sum",
                            "http_server_requests_seconds_bucket", "uri=\"/health/ready\"",
                            "uri=\"/api/funding/{reference}\"", "status=\"401\"", "jvm_memory_used_bytes", "process_uptime_seconds",
                            "application_ready_time_seconds", "hikaricp_connections_active",
                            "hikaricp_connections_pending", "hikaricp_connections_acquire_seconds",
                            "lettuce_seconds_count")
                    .doesNotContain("synthetic-identifier-", "synthetic-funding-", "synthetic-metrics-canary",
                            TOKEN, access, email, "net_sock_peer");
        }
    }

    private HttpResponse<String> post(HttpClient client, String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + appPort + path))
                .timeout(Duration.ofSeconds(8)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(HttpClient client, int port, String path, String token) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(8)).GET();
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
