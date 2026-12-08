package finwallet_api.common.observability;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

public final class TechnicalMetrics {
    public enum Operation { dispatch, retrieve, callback }
    private static final Duration[] GATEWAY_BUCKETS = {
            Duration.ofMillis(25), Duration.ofMillis(100), Duration.ofMillis(250),
            Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofSeconds(3)
    };

    private TechnicalMetrics() {}

    public static void gatewayRequest(MeterRegistry registry, Operation operation, long started,
                                      Integer status, Exception failure) {
        if (registry == null) return;
        try {
            String result = status != null ? status / 100 + "xx" : switch (failure) {
                case HttpConnectTimeoutException ignored -> "connect_timeout";
                case HttpTimeoutException ignored -> "read_timeout";
                case ConnectException ignored -> "connect_error";
                case InterruptedException ignored -> "interrupted";
                case null, default -> "transport_error";
            };
            Timer.builder("finwallet.gateway.request")
                    .description("Simulator HTTP exchange duration")
                    .tag("operation", operation.name()).tag("result", result)
                    .serviceLevelObjectives(GATEWAY_BUCKETS).register(registry)
                    .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        } catch (RuntimeException ignored) {
            // Recording is best effort, including after an accepted simulator response.
        }
    }
}
