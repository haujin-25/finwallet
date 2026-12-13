package finwallet_api.common.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.*;
import static org.springframework.transaction.support.TransactionSynchronization.*;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class FinancialMetricsTest {
    @Test
    void reconciliationDistinguishesAbsentCleanDiscrepantAndFailedRuns() {
        var registry = new SimpleMeterRegistry();
        var metrics = new FinancialMetrics(registry);
        var discrepancies = registry.get("finwallet.reconciliation.discrepancies").gauge();
        var timestamp = registry.get("finwallet.reconciliation.last.success.timestamp.seconds").gauge();
        var lastClean = registry.get("finwallet.reconciliation.last.clean.timestamp.seconds").gauge();

        assertThat(discrepancies.value()).isNaN();
        assertThat(timestamp.value()).isNaN();
        completion(() -> metrics.reconciliationCompleted(0, System.nanoTime()), STATUS_COMMITTED);
        assertThat(discrepancies.value()).isZero();
        assertThat(lastClean.value()).isGreaterThan(0);
        double cleanAt = lastClean.value();

        completion(() -> metrics.reconciliationCompleted(3, System.nanoTime()), STATUS_COMMITTED);
        double successfulAt = timestamp.value();
        assertThat(discrepancies.value()).isEqualTo(3);
        assertThat(lastClean.value()).isEqualTo(cleanAt);

        completion(() -> metrics.reconciliationCompleted(0, System.nanoTime()), STATUS_ROLLED_BACK);
        metrics.reconciliationFailed(System.nanoTime());
        assertThat(discrepancies.value()).isEqualTo(3);
        assertThat(timestamp.value()).isEqualTo(successfulAt);
        assertThat(registry.get("finwallet.reconciliation.execution").tag("outcome", "failed").timer().count())
                .isEqualTo(2);
    }

    @Test
    void metricSinkFailureCannotEscapeTheTransactionCallback() {
        var registry = mock(MeterRegistry.class);
        when(registry.counter("finwallet.financial.transitions", "kind", "withdrawal", "outcome", "reserved"))
                .thenThrow(new IllegalStateException("Synthetic meter failure"));
        var metrics = new FinancialMetrics(registry);
        assertThatCode(() -> completion(
                () -> metrics.transition(FinancialMetrics.Kind.withdrawal, FinancialMetrics.Transition.reserved),
                STATUS_COMMITTED)).doesNotThrowAnyException();
        verify(registry).counter("finwallet.financial.transitions", "kind", "withdrawal", "outcome", "reserved");
    }

    private static void completion(Runnable operation, int status) {
        TransactionSynchronizationManager.initSynchronization();
        try {
            operation.run();
            TransactionSynchronizationManager.getSynchronizations().forEach(callback -> callback.afterCompletion(status));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
