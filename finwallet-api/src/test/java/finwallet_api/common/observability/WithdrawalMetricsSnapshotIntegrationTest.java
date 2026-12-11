package finwallet_api.common.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import finwallet_api.funding.dto.FundingRequest;
import finwallet_api.funding.entity.FundingType;
import finwallet_api.funding.provider.PaymentProvider.Scenario;
import finwallet_api.funding.service.FundingService;
import finwallet_api.funding.service.FundingSettlementService;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest(properties = {
        "finwallet.deployment-mode=local",
        "server.address=127.0.0.1",
        "finwallet.dev.funding.enabled=true",
        "finwallet.dev.funding.token=integration-test-dev-funding-token"
})
@ActiveProfiles("test")
class WithdrawalMetricsSnapshotIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource database;
    @Autowired FundingService funding;
    @Autowired FundingSettlementService settlement;
    @Autowired TransactionTemplate transactions;
    @Autowired MeterRegistry appMeters;

    private long user;
    private long wallet;

    @BeforeEach
    void fixture() {
        user = jdbc.queryForObject("""
                INSERT INTO users(email, password_hash, full_name) VALUES (?, 'unused', 'Synthetic metrics')
                RETURNING id
                """, Long.class, UUID.randomUUID() + "@metrics.example.test");
        wallet = jdbc.queryForObject("INSERT INTO wallets (user_id) VALUES (?) RETURNING id", Long.class, user);
        var deposit = funding.request(user, FundingType.DEPOSIT, new FundingRequest(1000L, "seed", null));
        settlement.checkStatus(deposit.reference(), Scenario.SUCCESS);
    }

    @AfterEach
    void cleanup() {
        jdbc.update("DELETE FROM audit_events WHERE resource_type = 'FUNDING' AND resource_id IN "
                + "(SELECT reference FROM funding_operations WHERE wallet_id = ?)", wallet);
        jdbc.update("DELETE FROM funding_provider_events WHERE operation_reference IN "
                + "(SELECT reference FROM funding_operations WHERE wallet_id = ?)", wallet);
        jdbc.update("DELETE FROM funding_ledger_entries WHERE operation_id IN "
                + "(SELECT id FROM funding_operations WHERE wallet_id = ?)", wallet);
        jdbc.update("DELETE FROM funding_operations WHERE wallet_id = ?", wallet);
        jdbc.update("DELETE FROM wallets WHERE id = ?", wallet);
        jdbc.update("DELETE FROM users WHERE id = ?", user);
    }

    @Test
    void nestedWithdrawalDoesNotRecordReservationUntilCommitAndRollbackLeavesNoHold() {
        long before = jdbc.queryForObject("SELECT reserved_balance FROM wallets WHERE id = ?", Long.class, wallet);
        double reserved = transitions("reserved");
        double rolledBack = transitions("rolled_back");
        transactions.executeWithoutResult(status -> {
            funding.request(user, FundingType.WITHDRAWAL, new FundingRequest(200L, "nested", null));
            assertThat(transitions("reserved")).isEqualTo(reserved);
            status.setRollbackOnly();
        });
        assertThat(transitions("reserved")).isEqualTo(reserved);
        assertThat(transitions("rolled_back") - rolledBack).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT reserved_balance FROM wallets WHERE id = ?", Long.class, wallet))
                .isEqualTo(before);

        transactions.executeWithoutResult(status -> {
            funding.request(user, FundingType.WITHDRAWAL, new FundingRequest(200L, "committed", null));
            assertThat(transitions("reserved")).isEqualTo(reserved);
        });
        assertThat(transitions("reserved") - reserved).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT reserved_balance FROM wallets WHERE id = ?", Long.class, wallet))
                .isEqualTo(before + 200);
    }

    @Test
    void refreshReconstructsCurrentDatabaseStateAndPreservesFreshnessOnFailure() throws Exception {
        var registry = new SimpleMeterRegistry();
        var unavailable = new AtomicBoolean();
        var source = mock(DataSource.class);
        when(source.getConnection()).thenAnswer(call -> {
            if (unavailable.get()) throw new SQLException("Synthetic unavailable snapshot datasource");
            return database.getConnection();
        });
        var instant = new AtomicReference<>(Instant.EPOCH);
        var clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(call -> instant.get());
        var snapshot = new WithdrawalMetricsSnapshot(source, registry, false, clock);
        var count = registry.get("finwallet.withdrawals.pending").gauge();
        var unknown = registry.get("finwallet.withdrawals.unknown").gauge();
        var age = registry.get("finwallet.withdrawals.oldest.unknown.age.seconds").gauge();
        var refreshed = registry.get("finwallet.withdrawals.snapshot.timestamp.seconds").gauge();
        assertThat(count.value()).isNaN();
        assertThat(refreshed.value()).isNaN();
        snapshot.refresh();
        double basePending = count.value();
        double baseUnknown = unknown.value();

        var withdrawal = funding.request(user, FundingType.WITHDRAWAL, new FundingRequest(200L, "pending", null));
        assertThat(count.value()).isEqualTo(basePending);
        snapshot.refresh();
        assertThat(count.value()).isEqualTo(basePending + 1);
        assertThat(unknown.value()).isEqualTo(baseUnknown);

        var review = settlement.checkStatus(withdrawal.reference(), Scenario.TIMEOUT);
        instant.set(review.reviewRequiredAt().toInstant().plusSeconds(121));
        var restartedRegistry = new SimpleMeterRegistry();
        var reconstructed = new WithdrawalMetricsSnapshot(source, restartedRegistry, false, clock);
        reconstructed.refresh();
        assertThat(restartedRegistry.get("finwallet.withdrawals.unknown").gauge().value()).isEqualTo(baseUnknown + 1);
        snapshot.refresh();
        assertThat(age.value()).isGreaterThanOrEqualTo(120);
        double lastRefresh = refreshed.value();

        unavailable.set(true);
        instant.updateAndGet(value -> value.plusSeconds(30));
        snapshot.refresh();
        assertThat(unknown.value()).isEqualTo(baseUnknown + 1);
        assertThat(refreshed.value()).isEqualTo(lastRefresh);
        instant.updateAndGet(value -> value.plusSeconds(120));
        assertThat(unknown.value()).isNaN();
        assertThat(count.value()).isNaN();
        assertThat(age.value()).isNaN();
        assertThat(refreshed.value()).isEqualTo(lastRefresh);

        unavailable.set(false);
        settlement.checkStatus(withdrawal.reference(), Scenario.SUCCESS);
        snapshot.refresh();
        assertThat(count.value()).isEqualTo(basePending);
        assertThat(unknown.value()).isEqualTo(baseUnknown);
        assertThat(refreshed.value()).isGreaterThan(lastRefresh);
    }

    private double transitions(String outcome) {
        var meter = appMeters.find("finwallet.financial.transitions")
                .tags("kind", "withdrawal", "outcome", outcome).counter();
        return meter == null ? 0 : meter.count();
    }
}
