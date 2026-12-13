package finwallet_api.funding.service;

import finwallet_api.common.observability.OperationalTracing;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import static finwallet_api.common.observability.OperationalLog.*;
import finwallet_api.funding.repository.WithdrawalQueries;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class WithdrawalSweep {

    private final WithdrawalQueries queries;
    private final WithdrawalProperties settings;
    private final FundingSettlementService settlement;

    public WithdrawalSweep(WithdrawalQueries queries, WithdrawalProperties settings, FundingSettlementService settlement) {
        this.queries = queries;
        this.settings = settings;
        this.settlement = settlement;
    }

    @Scheduled(initialDelayString = "${finwallet.withdrawal.sweep-delay}",
               fixedDelayString = "${finwallet.withdrawal.sweep-delay}")
    public void sweep() {
        var due = queries.due(settings.batchSize());
        if (due.isEmpty()) return;
        try (var trace = OperationalTracing.start(Origin.backend, OperationalTracing.Operation.withdrawal_sweep,
                SpanKind.INTERNAL, Context.root())) {
            for (String reference : due) {
                long started = System.nanoTime();
                try (var context = scope(null, null)) {
                    try {
                        settlement.expire(reference);
                        emit(Origin.backend, LogEvent.scheduled_job, Operation.withdrawal_sweep, Result.completed, started, null);
                    } catch (RuntimeException failure) {
                        trace.failed();
                        // A failed transaction leaves the deadline in place for the next sweep.
                        emit(Origin.backend, LogEvent.scheduled_job, Operation.withdrawal_sweep, Result.failed, started, null);
                    }
                }
            }
        }
    }
}
