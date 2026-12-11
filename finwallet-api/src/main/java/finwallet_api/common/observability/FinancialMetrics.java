package finwallet_api.common.observability;

import static org.springframework.transaction.support.TransactionSynchronization.*;

import finwallet_api.funding.entity.FundingOperation;
import finwallet_api.funding.entity.FundingType;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;

@Component
public class FinancialMetrics {
    public enum Kind { transfer, reversal, deposit, withdrawal, refund }
    public enum Transition {
        posted, replayed, requested, reserved, dispatched, review_required, cancelled, expired,
        settled, definitive_failure, rolled_back, completion_unknown
    }
    public enum RequestResult { accepted, conflict, insufficient_funds, rejected, failed }
    public enum ProviderResult { attempt, unavailable, rejected, verified, error, duplicate, conflict }
    private enum ReconciliationResult { clean, discrepancies, failed }

    private record ReportSnapshot(int discrepancies, long timestamp, long lastClean) {}

    private final MeterRegistry registry;
    private final AtomicReference<ReportSnapshot> lastReport = new AtomicReference<>();

    public FinancialMetrics(MeterRegistry registry) {
        this.registry = registry;
        record(() -> {
            Gauge.builder("finwallet.reconciliation.discrepancies", lastReport,
                    value -> value.get() == null ? Double.NaN : value.get().discrepancies()).register(registry);
            Gauge.builder("finwallet.reconciliation.last.success.timestamp.seconds", lastReport,
                    value -> value.get() == null ? Double.NaN : value.get().timestamp()).register(registry);
            Gauge.builder("finwallet.reconciliation.last.clean.timestamp.seconds", lastReport,
                    value -> value.get() == null || value.get().lastClean() == 0
                            ? Double.NaN : value.get().lastClean()).register(registry);
        });
    }

    public static Kind kind(FundingOperation operation) {
        return operation.isRefund() ? Kind.refund
                : operation.getOperationType() == FundingType.DEPOSIT ? Kind.deposit : Kind.withdrawal;
    }

    public void transferAttempt() {
        record(() -> registry.counter("finwallet.transfer.attempts").increment());
    }

    public void transferRequest(RequestResult outcome, long started) {
        record(() -> registry.timer("finwallet.transfer.request", "outcome", outcome.name())
                .record(System.nanoTime() - started, TimeUnit.NANOSECONDS));
    }

    public void transition(Kind kind, Transition result) {
        transition(kind, result, null);
    }

    public void transition(Kind kind, Transition result, Duration settlementAge) {
        TransactionCompletion.observe(status -> record(() -> {
            Transition observed = switch (status) {
                case STATUS_COMMITTED -> result;
                case STATUS_ROLLED_BACK -> Transition.rolled_back;
                default -> Transition.completion_unknown;
            };
            registry.counter("finwallet.financial.transitions", "kind", kind.name(), "outcome", observed.name())
                    .increment();
            if (status == STATUS_COMMITTED && settlementAge != null && !settlementAge.isNegative()) {
                registry.timer("finwallet.funding.settlement.age", "kind", kind.name(), "outcome", result.name())
                        .record(settlementAge);
            }
        }));
    }

    public void verification(ProviderResult outcome) {
        record(() -> registry.counter("finwallet.provider.verification", "outcome", outcome.name()).increment());
    }

    public void receipt(ProviderResult outcome) {
        TransactionCompletion.observe(status -> {
            if (status == STATUS_COMMITTED) record(() ->
                    registry.counter("finwallet.provider.receipts", "outcome", outcome.name()).increment());
        });
    }

    public void notificationRejected() {
        record(() -> registry.counter("finwallet.provider.notifications.rejected").increment());
    }

    public void reconciliationCompleted(int discrepancyCount, long started) {
        TransactionCompletion.observe(status -> {
            if (status != STATUS_COMMITTED) {
                reconciliationFailed(started);
                return;
            }
            record(() -> {
                long now = Instant.now().getEpochSecond();
                lastReport.updateAndGet(previous -> new ReportSnapshot(discrepancyCount, now,
                        discrepancyCount == 0 ? now : previous == null ? 0 : previous.lastClean()));
                reconciliationTimer(discrepancyCount == 0 ? ReconciliationResult.clean
                        : ReconciliationResult.discrepancies, started);
            });
        });
    }

    public void reconciliationFailed(long started) {
        record(() -> reconciliationTimer(ReconciliationResult.failed, started));
    }

    private void reconciliationTimer(ReconciliationResult outcome, long started) {
        registry.timer("finwallet.reconciliation.execution", "outcome", outcome.name())
                .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
    }

    private static void record(Runnable operation) {
        try {
            operation.run();
        } catch (RuntimeException ignored) {
            // Operational measurements are never authoritative financial evidence.
        }
    }
}
