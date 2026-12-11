package finwallet_api.funding.gateway;

import finwallet_api.common.observability.OperationalTracing;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import static finwallet_api.common.observability.OperationalLog.*;
import finwallet_api.funding.service.FundingSettlementService;
import finwallet_gateway.protocol.GatewayProtocol;
import finwallet_gateway.protocol.GatewayProtocol.Payment;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(name = "finwallet.gateway.enabled", havingValue = "true")
public class GatewayDispatch {

    private static final String ELIGIBLE = """
            f.provider_id = 'HTTP_SIMULATOR' AND f.status = 'PENDING'
            AND f.gateway_acknowledged_at IS NULL AND f.gateway_attempts < 6
            AND (f.gateway_next_attempt_at IS NULL OR f.gateway_next_attempt_at <= statement_timestamp())
            AND (f.original_funding_id IS NULL OR (w.status = 'ACTIVE'
                AND (f.refund_due_at IS NULL OR f.refund_due_at > statement_timestamp())))
            AND (f.operation_type = 'DEPOSIT' OR (w.status = 'ACTIVE'
                AND f.withdrawal_state IN ('AWAITING_DISPATCH', 'PROCESSING')
                AND f.next_action_at > statement_timestamp()))
            """;

    private final JdbcTemplate jdbc;
    private final FundingSettlementService settlement;
    private final GatewayHttpAdapter adapter;
    private final TransactionTemplate refundDispatch;

    GatewayDispatch(JdbcTemplate jdbc, FundingSettlementService settlement, GatewayHttpAdapter adapter,
                    PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.settlement = settlement;
        this.adapter = adapter;
        this.refundDispatch = new TransactionTemplate(transactions);
        refundDispatch.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Scheduled(initialDelayString = "${finwallet.gateway.dispatch-delay}",
               fixedDelayString = "${finwallet.gateway.dispatch-delay}")
    @Transactional(propagation = Propagation.NEVER)
    public void dispatchDue() {
        List<Candidate> due = jdbc.query("""
                SELECT f.provider_reference, f.reference, f.amount, f.currency, f.operation_type, f.merchant_account,
                       f.withdrawal_state, f.original_provider_reference
                FROM funding_operations f JOIN wallets w ON w.id = f.wallet_id
                WHERE
                """ + ELIGIBLE + " ORDER BY f.gateway_next_attempt_at NULLS FIRST, f.id LIMIT 20",
                (row, index) -> new Candidate(new Payment(row.getString(1), row.getString(2), row.getLong(3),
                        row.getString(4), row.getString(5), row.getString(6), row.getString(2), row.getString(8)), row.getString(7)));
        if (due.isEmpty()) return;
        try (var trace = OperationalTracing.start(Origin.backend, OperationalTracing.Operation.gateway_dispatch,
                SpanKind.INTERNAL, Context.root())) {
            for (Candidate candidate : due) {
                long started = System.nanoTime();
                try (var context = scope(null, null)) {
                    try {
                        dispatch(candidate);
                        emit(Origin.backend, LogEvent.scheduled_job, Operation.gateway_dispatch, Result.completed, started, null);
                    } catch (RuntimeException failure) {
                        trace.failed();
                        emit(Origin.backend, LogEvent.scheduled_job, Operation.gateway_dispatch, Result.failed, started, null);
                    }
                }
            }
        }
    }

    private void dispatch(Candidate candidate) {
        Payment payment = candidate.payment();
        String reference = payment.instructionReference();
        if ("AWAITING_DISPATCH".equals(candidate.phase()) && !settlement.claimForDispatch(reference)) {
            return;
        }
        int reserved;
        if (payment.originalTransactionReference() == null) {
            reserved = reserveAttempt(reference);
        } else {
            // Lock the wallet before claiming an HTTP attempt, even for a credit-only payout return.
            // A freeze taking this lock first blocks dispatch. The lock is released before any HTTP I/O.
            reserved = refundDispatch.execute(status -> {
                jdbc.queryForObject("""
                        SELECT w.id FROM wallets w JOIN funding_operations f ON f.wallet_id = w.id
                        WHERE f.reference = ? FOR UPDATE OF w
                        """, Long.class, reference);
                return reserveAttempt(reference);
            });
        }
        if (reserved == 1 && adapter.initiate(payment)) {
            jdbc.update("""
                    UPDATE funding_operations SET gateway_acknowledged_at = clock_timestamp()
                    WHERE reference = ? AND provider_id = ?
                    """, reference, GatewayProtocol.PROVIDER);
        }
    }

    private int reserveAttempt(String reference) {
        return jdbc.update("""
                UPDATE funding_operations f SET gateway_attempts = f.gateway_attempts + 1,
                    gateway_next_attempt_at = statement_timestamp()
                        + LEAST(60, 5 * power(2, f.gateway_attempts)) * INTERVAL '1 second'
                FROM wallets w WHERE w.id = f.wallet_id AND f.reference = ?
                    AND (f.operation_type = 'DEPOSIT' OR f.withdrawal_state = 'PROCESSING')
                    AND
                """ + ELIGIBLE, reference);
    }

    private record Candidate(Payment payment, String phase) {}
}
