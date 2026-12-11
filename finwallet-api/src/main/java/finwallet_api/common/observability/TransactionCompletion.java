package finwallet_api.common.observability;

import java.util.function.IntConsumer;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Registers best-effort telemetry with the current owning transaction. */
public final class TransactionCompletion {
    private TransactionCompletion() {}

    public static void observe(IntConsumer observer) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return;
        try {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    try {
                        observer.accept(status);
                    } catch (RuntimeException ignored) {
                        // Telemetry cannot change the financial outcome.
                    }
                }
            });
        } catch (RuntimeException ignored) {
            // Never fall back to recording a commit without transaction evidence.
        }
    }
}
