package finwallet_api.funding.repository;

import finwallet_api.funding.provider.PaymentProvider.Confirmation;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class FundingProviderEventRepository {

    public enum Decision { APPLIED, ACKNOWLEDGED, CONFLICT }

    private final JdbcTemplate jdbc;

    public FundingProviderEventRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Receipt record(String providerId, String reference, Confirmation confirmation, Decision decision) {
        OffsetDateTime occurred = confirmation.occurredAt().truncatedTo(ChronoUnit.MICROS).atOffset(ZoneOffset.UTC);
        int inserted = jdbc.update("""
                INSERT INTO funding_provider_events
                    (provider_id, event_id, operation_reference, transaction_reference, merchant_account,
                     amount, currency, direction, outcome, occurred_at, disposition, original_provider_reference)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (provider_id, event_id) DO NOTHING
                """, providerId, confirmation.eventId(), reference, confirmation.transactionReference(),
                confirmation.merchantAccount(), confirmation.amount(), confirmation.currency(),
                confirmation.direction().name(), confirmation.outcome().name(), occurred, decision.name(), confirmation.originalTransactionReference());
        if (inserted == 1) {
            return new Receipt(true, decision);
        }

        // READ COMMITTED sees the winning insert after a concurrent ON CONFLICT wait.
        Decision recorded = jdbc.queryForObject("""
                SELECT CASE WHEN operation_reference = ? AND transaction_reference = ?
                             AND merchant_account = ? AND amount = ? AND currency = ? AND direction = ?
                             AND outcome = ? AND occurred_at = ?
                             AND original_provider_reference IS NOT DISTINCT FROM ?
                            THEN disposition ELSE 'CONFLICT' END AS decision
                FROM funding_provider_events WHERE provider_id = ? AND event_id = ?
                """, (row, index) -> Decision.valueOf(row.getString("decision")),
                reference, confirmation.transactionReference(), confirmation.merchantAccount(), confirmation.amount(),
                confirmation.currency(), confirmation.direction().name(), confirmation.outcome().name(), occurred,
                confirmation.originalTransactionReference(), providerId, confirmation.eventId());
        return new Receipt(false, recorded);
    }

    public boolean hasConflict(String reference) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM funding_provider_events
                    WHERE operation_reference = ? AND disposition = 'CONFLICT')
                """, Boolean.class, reference));
    }

    public record Receipt(boolean inserted, Decision decision) {}
}
