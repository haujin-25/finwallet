package finwallet_gateway;

import finwallet_gateway.protocol.GatewayProtocol;
import finwallet_gateway.protocol.GatewayProtocol.Event;
import finwallet_gateway.protocol.GatewayProtocol.Payment;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

final class GatewayStore {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    GatewayStore(DataSource dataSource) {
        jdbc = new JdbcTemplate(dataSource);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    boolean accept(Payment payment, GatewayServer.Scenario scenario, Duration delay) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            if (payment.originalTransactionReference() != null && !refundWithinLimit(payment)) {
                return false;
            }
            int added = jdbc.update("""
                    INSERT INTO gateway_payments (transaction_reference, instruction_reference, merchant_account,
                        idempotency_key, amount, currency, direction, original_transaction_reference)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING
                    """, payment.transactionReference(), payment.instructionReference(), payment.merchantAccount(),
                    payment.idempotencyKey(), payment.amount(), payment.currency(), payment.direction(),
                    payment.originalTransactionReference());
            if (added == 0) {
                return previous(payment).filter(payment::equals).isPresent();
            }
            schedule(payment, scenario, delay);
            return true;
        }));
    }

    private Optional<Payment> previous(Payment payment) {
        return jdbc.query("""
                SELECT transaction_reference, instruction_reference, amount, currency, direction,
                       merchant_account, idempotency_key, original_transaction_reference FROM gateway_payments
                WHERE merchant_account = ? AND idempotency_key = ?
                """, (row, i) -> new Payment(row.getString(1), row.getString(2), row.getLong(3),
                row.getString(4), row.getString(5), row.getString(6), row.getString(7), row.getString(8)),
                payment.merchantAccount(), payment.idempotencyKey()).stream().findFirst();
    }

    private boolean refundWithinLimit(Payment payment) {
        // Serialize every refund of an original payment, including submissions on different HTTP threads.
        // A transaction-scoped lock avoids granting UPDATE on immutable payment instructions.
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                (row, index) -> null, payment.originalTransactionReference());
        var maximum = jdbc.queryForList("""
                SELECT p.amount FROM gateway_payments p
                WHERE p.transaction_reference = ? AND p.original_transaction_reference IS NULL
                    AND p.merchant_account = ? AND p.currency = ? AND p.direction <> ?
                    AND EXISTS (SELECT 1 FROM gateway_webhook_outbox o
                        WHERE o.transaction_reference = p.transaction_reference AND o.canonical
                            AND o.outcome = 'SUCCESS' AND o.available_at <= statement_timestamp())
                """, Long.class, payment.originalTransactionReference(), payment.merchantAccount(),
                payment.currency(), payment.direction()).stream().findFirst();
        if (maximum.isEmpty()) {
            return false;
        }
        var existing = previous(payment);
        if (existing.isPresent()) {
            return payment.equals(existing.get());
        }
        BigDecimal committed = jdbc.queryForObject("""
                SELECT coalesce(sum(p.amount), 0) FROM gateway_payments p
                WHERE p.original_transaction_reference = ?
                    AND NOT EXISTS (SELECT 1 FROM gateway_webhook_outbox o
                        WHERE o.transaction_reference = p.transaction_reference AND o.canonical
                            AND o.outcome = 'DEFINITIVE_FAILURE' AND o.available_at <= statement_timestamp())
                """, BigDecimal.class, payment.originalTransactionReference());
        return committed.add(BigDecimal.valueOf(payment.amount())).compareTo(BigDecimal.valueOf(maximum.get())) <= 0;
    }

    private void schedule(Payment payment, GatewayServer.Scenario scenario, Duration delay) {
        OffsetDateTime accepted = jdbc.queryForObject("SELECT accepted_at FROM gateway_payments WHERE transaction_reference = ?",
                OffsetDateTime.class, payment.transactionReference());
        if (scenario == GatewayServer.Scenario.TIMEOUT) {
            return;
        }
        OffsetDateTime due = scenario == GatewayServer.Scenario.DELAYED ? accepted.plus(delay) : accepted;
        String outcome = scenario == GatewayServer.Scenario.FAILURE ? "DEFINITIVE_FAILURE" : "SUCCESS";
        UUID terminal = UUID.randomUUID();
        OffsetDateTime terminalTime = scenario == GatewayServer.Scenario.OUT_OF_ORDER ? due.plusNanos(1_000_000) : due;
        enqueue(payment, terminal, outcome, terminalTime, due, true);
        switch (scenario) {
            case DUPLICATE -> enqueue(payment, terminal, outcome, due, due.plusNanos(25_000_000), false);
            case OUT_OF_ORDER -> enqueue(payment, UUID.randomUUID(), "PROCESSING", accepted, due.plusNanos(25_000_000), false);
            case CONFLICT -> enqueue(payment, UUID.randomUUID(), "DEFINITIVE_FAILURE", due.plusNanos(1_000_000),
                    due.plusNanos(25_000_000), false);
            default -> { }
        }
    }

    private void enqueue(Payment payment, UUID id, String outcome, OffsetDateTime occurred, OffsetDateTime due,
                         boolean canonical) {
        var event = new Event(GatewayProtocol.PROVIDER, id.toString(), payment.instructionReference(),
                payment.transactionReference(), payment.amount(), payment.currency(), payment.direction(),
                payment.merchantAccount(), occurred.toInstant().toString(), outcome, payment.originalTransactionReference());
        jdbc.update("""
                INSERT INTO gateway_webhook_outbox (transaction_reference, event_id, payload, canonical,
                    available_at, next_attempt_at, outcome) VALUES (?, ?, ?, ?, ?, ?, ?)
                """, payment.transactionReference(), id, GatewayProtocol.JSON.writeValueAsBytes(event), canonical,
                due, due, outcome);
    }

    Optional<byte[]> canonical(String reference) {
        return jdbc.query("""
                SELECT payload FROM gateway_webhook_outbox WHERE transaction_reference = ? AND canonical
                    AND available_at <= statement_timestamp()
                """, (row, i) -> row.getBytes(1), reference).stream().findFirst();
    }

    void retireExhausted(int maxAttempts) {
        jdbc.update("""
                UPDATE gateway_webhook_outbox SET dead_at = statement_timestamp()
                WHERE delivered_at IS NULL AND dead_at IS NULL AND next_attempt_at <= statement_timestamp()
                    AND attempts >= ?
                """, maxAttempts);
    }

    Optional<Delivery> claim(int maxAttempts) {
        return jdbc.query("""
                WITH due AS (
                    SELECT id FROM gateway_webhook_outbox WHERE delivered_at IS NULL AND dead_at IS NULL
                        AND next_attempt_at <= statement_timestamp() AND attempts < ?
                    ORDER BY next_attempt_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE gateway_webhook_outbox o SET attempts = o.attempts + 1,
                    next_attempt_at = statement_timestamp() + INTERVAL '30 seconds'
                FROM due WHERE o.id = due.id RETURNING o.id, o.payload, o.attempts
                """, (row, i) -> new Delivery(row.getLong(1), row.getBytes(2), row.getInt(3)), maxAttempts)
                .stream().findFirst();
    }

    void finish(Delivery job, boolean delivered, boolean dead, long backoffMillis) {
        jdbc.update("""
                UPDATE gateway_webhook_outbox
                SET delivered_at = CASE WHEN ? THEN clock_timestamp() ELSE NULL END,
                    dead_at = CASE WHEN ? THEN clock_timestamp() ELSE NULL END,
                    next_attempt_at = clock_timestamp() + ? * INTERVAL '1 millisecond'
                WHERE id = ? AND attempts = ? AND delivered_at IS NULL AND dead_at IS NULL
                """, delivered, dead, backoffMillis, job.id(), job.attempt());
    }

    record Delivery(long id, byte[] payload, int attempt) {}
}
