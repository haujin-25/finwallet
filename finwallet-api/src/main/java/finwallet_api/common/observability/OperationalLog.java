package finwallet_api.common.observability;

import java.time.Instant;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import static org.springframework.transaction.support.TransactionSynchronization.*;
import tools.jackson.databind.json.JsonMapper;

public final class OperationalLog {

    public static final String REQUEST_HEADER = "X-Request-ID";
    public static final String CORRELATION_HEADER = "X-Correlation-ID";
    private static final Pattern UUID_TEXT = Pattern.compile(
            "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public enum Origin { backend, gateway }
    public enum LogEvent {
        http_completed, http_failed, gateway_request, gateway_callback, provider_verification,
        settlement, transfer, funding, refund, scheduled_job, reconciliation
    }
    public enum Operation {
        http, dispatch, retrieve, callback, verify, settle, post_transfer, create_funding, create_refund,
        gateway_outbox, gateway_dispatch, withdrawal_sweep, refresh_cleanup, recovery_delivery, ledger_reconciliation
    }
    public enum Result {
        completed, rejected, failed, unavailable, interrupted, replay, conflict, committed, rolled_back,
        unresolved, discrepancies
    }

    private OperationalLog() {}

    public static boolean valid(String value) {
        return value != null && value.length() == 36 && UUID_TEXT.matcher(value).matches();
    }

    public static String correlationId() {
        return MDC.get("correlationId");
    }

    public static Scope scope(String requestId, String trustedCorrelation) {
        Map<String, String> previous = MDC.getCopyOfContextMap();
        MDC.remove("requestId");
        MDC.remove("downstreamRequestId");
        if (valid(requestId)) MDC.put("requestId", requestId);
        MDC.put("correlationId", valid(trustedCorrelation) ? trustedCorrelation
                : valid(requestId) ? requestId : UUID.randomUUID().toString());
        return () -> {
            if (previous == null) MDC.clear();
            else MDC.setContextMap(previous);
        };
    }

    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    public static Result httpOutcome(int status) {
        return status >= 500 ? Result.failed : status >= 400 ? Result.rejected : Result.completed;
    }

    public static void emit(Origin service, LogEvent event, Operation operation, Result outcome,
                            long started, Integer status) {
        write(System.out::println, service, event, operation, outcome, started, status);
    }

    public static void afterCompletion(LogEvent event, Operation operation, Result outcome, long started) {
        TransactionCompletion.observe(status -> emit(Origin.backend, event, operation, switch (status) {
            case STATUS_COMMITTED -> outcome;
            case STATUS_ROLLED_BACK -> Result.rolled_back;
            default -> Result.failed;
        }, started, null));
    }

    static void write(Consumer<String> sink, Origin service, LogEvent event, Operation operation,
                      Result outcome, long started, Integer status) {
        try {
            boolean failure = outcome == Result.failed || outcome == Result.unavailable;
            var fields = new LinkedHashMap<String, Object>();
            fields.put("timestamp", Instant.now().toString());
            fields.put("level", failure || outcome == Result.discrepancies ? "WARN" : "INFO");
            fields.put("service", "finwallet-" + service.name());
            String environment = System.getenv("FINWALLET_LOG_ENVIRONMENT");
            if ("local".equals(environment) || "ci".equals(environment) || "production".equals(environment)) {
                fields.put("environment", environment);
            }
            fields.put("event", event.name());
            fields.put("operation", operation.name());
            fields.put("outcome", outcome.name());
            if (failure) fields.put("errorCategory", outcome == Result.unavailable ? "transport" : "operation");
            for (String id : new String[]{"requestId", "correlationId", "downstreamRequestId"}) {
                String value = MDC.get(id);
                if (valid(value)) fields.put(id, value);
            }
            var trace = Span.current().getSpanContext();
            if (trace.isValid()) {
                fields.put("traceId", trace.getTraceId());
                fields.put("spanId", trace.getSpanId());
            }
            fields.put("durationMs", (System.nanoTime() - started) / 1_000_000);
            if (status != null) fields.put("status", status);
            sink.accept(JSON.writeValueAsString(fields));
        } catch (RuntimeException ignored) {
            // Operational output is best effort, including after database commit.
        }
    }

    static void traceCompleted(SpanData data) {
        try {
            var fields = new LinkedHashMap<String, Object>();
            fields.put("service", "finwallet-" + data.getInstrumentationScopeInfo().getName());
            fields.put("event", "trace_completed");
            fields.put("operation", data.getName());
            fields.put("kind", data.getKind().name());
            fields.put("traceId", data.getTraceId());
            fields.put("spanId", data.getSpanId());
            if (data.getParentSpanContext().isValid()) fields.put("parentSpanId", data.getParentSpanId());
            String request = MDC.get("requestId");
            if (valid(request)) fields.put("requestId", request);
            String downstream = MDC.get("downstreamRequestId");
            if (valid(downstream)) fields.put("downstreamRequestId", downstream);
            fields.put("durationMs", (data.getEndEpochNanos() - data.getStartEpochNanos()) / 1_000_000);
            fields.put("outcome", data.getStatus().getStatusCode().name());
            System.out.println(JSON.writeValueAsString(fields));
        } catch (RuntimeException ignored) {
            // Evidence is optional and cannot change a request outcome.
        }
    }
}
