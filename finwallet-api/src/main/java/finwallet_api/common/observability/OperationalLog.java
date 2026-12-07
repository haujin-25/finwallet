package finwallet_api.common.observability;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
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
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return;
        try {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    emit(Origin.backend, event, operation, switch (status) {
                        case STATUS_COMMITTED -> outcome;
                        case STATUS_ROLLED_BACK -> Result.rolled_back;
                        default -> Result.failed;
                    }, started, null);
                }
            });
        } catch (RuntimeException ignored) {
            // Transaction synchronization is diagnostic only.
        }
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
            fields.put("durationMs", (System.nanoTime() - started) / 1_000_000);
            if (status != null) fields.put("status", status);
            sink.accept(JSON.writeValueAsString(fields));
        } catch (RuntimeException ignored) {
            // Operational output is best effort, including after database commit.
        }
    }
}
