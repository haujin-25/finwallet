package finwallet_api.funding;

import finwallet_api.funding.dto.FundingRequest;
import finwallet_api.funding.dto.FundingResponse;
import finwallet_api.funding.entity.FundingStatus;
import finwallet_api.funding.entity.FundingType;
import finwallet_api.funding.entity.WithdrawalState;
import finwallet_api.funding.provider.PaymentProvider;
import finwallet_api.funding.provider.PaymentProvider.Confirmation;
import finwallet_api.funding.provider.PaymentProvider.Evidence;
import finwallet_api.funding.provider.PaymentProvider.Instruction;
import finwallet_api.funding.provider.PaymentProvider.Outcome;
import finwallet_api.funding.provider.PaymentProvider.Scenario;
import finwallet_api.funding.provider.PaymentProvider.Verification;
import finwallet_api.funding.service.FundingService;
import finwallet_api.funding.service.FundingSettlementService;
import finwallet_api.funding.service.FundingStateConflictException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "finwallet.deployment-mode=local", "server.address=127.0.0.1",
        "finwallet.dev.funding.enabled=true", "finwallet.dev.funding.token=integration-test-dev-funding-token"
})
@ActiveProfiles("test")
@Import(ProviderConfirmationIntegrationTest.TestAdapterConfig.class)
class ProviderConfirmationIntegrationTest {

    private static final String PROVIDER = "TEST_PROVIDER";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private FundingService funding;
    @Autowired private FundingSettlementService settlement;
    @Autowired private TransactionTemplate transactions;

    private long userId;
    private long walletId;

    @BeforeEach
    void createFixture() {
        userId = jdbc.queryForObject("""
                INSERT INTO users (email,password_hash,full_name) VALUES (?, 'unused', 'Provider Fixture') RETURNING id
                """, Long.class, UUID.randomUUID() + "@provider.finwallet.test");
        walletId = jdbc.queryForObject("INSERT INTO wallets (user_id) VALUES (?) RETURNING id", Long.class, userId);
        var seed = funding.request(userId, FundingType.DEPOSIT, new FundingRequest(1000L, "seed", null));
        settlement.checkStatus(seed.reference(), Scenario.SUCCESS);
    }

    @AfterEach
    void cleanup() {
        jdbc.update("""
                DELETE FROM funding_provider_events WHERE operation_reference IN
                    (SELECT reference FROM funding_operations WHERE wallet_id = ?)
                """, walletId);
        jdbc.update("""
                DELETE FROM audit_events WHERE resource_type = 'FUNDING' AND resource_id IN
                    (SELECT reference FROM funding_operations WHERE wallet_id = ?)
                """, walletId);
        jdbc.update("""
                DELETE FROM funding_ledger_entries WHERE operation_id IN
                    (SELECT id FROM funding_operations WHERE wallet_id = ?)
                """, walletId);
        jdbc.update("DELETE FROM funding_operations WHERE wallet_id = ?", walletId);
        jdbc.update("DELETE FROM wallets WHERE id = ?", walletId);
        jdbc.update("DELETE FROM users WHERE id = ?", userId);
    }

    @Test
    void forgedFailureCannotReleaseAReservedWithdrawal() {
        var operation = instruction(FundingType.WITHDRAWAL);
        assertThat(settlement.claimForDispatch(operation.reference())).isTrue();
        Confirmation forged = evidence(operation, Outcome.DEFINITIVE_FAILURE, UUID.randomUUID().toString());
        assertThatThrownBy(() -> settlement.acceptEvidence(operation.reference(), new RawPayload(forged)))
                .isInstanceOf(FundingStateConflictException.class);
        assertThat(funding.get(userId, operation.reference()).withdrawalState()).isEqualTo(WithdrawalState.PROCESSING);
        assertBalances(1000, 200);
        assertThat(decisions(operation)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"amount", "currency", "direction", "merchant", "transaction", "timestamp"})
    void verifiedEvidenceStillMustMatchItsOriginalInstruction(String mismatch) {
        var operation = instruction(FundingType.DEPOSIT);
        Confirmation good = evidence(operation, Outcome.SUCCESS, UUID.randomUUID().toString());
        Confirmation wrong = new Confirmation(
                mismatch.equals("transaction") ? "another-transaction" : good.transactionReference(),
                good.eventId(), mismatch.equals("amount") ? 201 : good.amount(),
                mismatch.equals("currency") ? "USD" : good.currency(),
                mismatch.equals("direction") ? FundingType.WITHDRAWAL : good.direction(),
                mismatch.equals("merchant") ? "other-merchant" : good.merchantAccount(),
                mismatch.equals("timestamp") ? good.occurredAt().minusSeconds(1) : good.occurredAt(),
                good.verification(), good.outcome());

        assertThatThrownBy(() -> settle(operation, wrong)).isInstanceOf(FundingStateConflictException.class);
        assertThat(decisions(operation)).isEmpty();
        assertBalances(1000, 0);
        assertThat(settle(operation, good).status()).isEqualTo(FundingStatus.COMPLETED);
        assertBalances(1200, 0);
    }

    @Test
    void concurrentDuplicateEvidencePostsOnceAndReusedIdCannotChangeItsMeaning() throws Exception {
        var operation = instruction(FundingType.DEPOSIT);
        String eventId = UUID.randomUUID().toString();
        var event = evidence(operation, Outcome.SUCCESS, eventId);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                start.await();
                return settle(operation, event);
            });
            var second = executor.submit(() -> {
                start.await();
                return settle(operation, event);
            });
            start.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(second.get(10, TimeUnit.SECONDS));
        }
        assertBalances(1200, 0);
        assertThat(entries(operation)).isEqualTo(2);
        assertThat(decisions(operation)).containsExactly("APPLIED");

        assertThatThrownBy(() -> settle(operation, evidence(operation, Outcome.DEFINITIVE_FAILURE, eventId)))
                .isInstanceOf(FundingStateConflictException.class);
        var other = instruction(FundingType.DEPOSIT);
        assertThatThrownBy(() -> settle(other, evidence(other, Outcome.SUCCESS, eventId)))
                .isInstanceOf(FundingStateConflictException.class);
        assertThat(decisions(other)).isEmpty();
        assertBalances(1200, 0);
    }

    @Test
    void lateSuccessResolvesUnknownAndOutOfOrderEvidenceCannotUndoIt() {
        var operation = instruction(FundingType.WITHDRAWAL);
        assertThat(settlement.claimForDispatch(operation.reference())).isTrue();
        jdbc.update("UPDATE funding_operations SET next_action_at = clock_timestamp() WHERE reference = ?",
                operation.reference());
        settlement.expire(operation.reference());
        assertThat(funding.get(userId, operation.reference()).withdrawalState()).isEqualTo(WithdrawalState.UNKNOWN);
        var observation = evidence(operation, Outcome.PROCESSING, UUID.randomUUID().toString());
        assertThat(settle(operation, observation).withdrawalState()).isEqualTo(WithdrawalState.UNKNOWN);
        assertBalances(1000, 200);
        var finalEvent = evidence(operation, Outcome.SUCCESS, UUID.randomUUID().toString());
        var success = new Confirmation(finalEvent.transactionReference(), finalEvent.eventId(), finalEvent.amount(),
                finalEvent.currency(), finalEvent.direction(), finalEvent.merchantAccount(),
                finalEvent.occurredAt().plusMillis(10), finalEvent.verification(), finalEvent.outcome());
        var completed = settle(operation, success);
        assertThat(completed.status()).isEqualTo(FundingStatus.COMPLETED);
        assertThat(settle(operation, observation)).isEqualTo(completed);
        assertThat(settle(operation, evidence(operation, Outcome.PROCESSING, UUID.randomUUID().toString())))
                .isEqualTo(completed);
        assertThat(settle(operation, evidence(operation, Outcome.SUCCESS, UUID.randomUUID().toString())))
                .isEqualTo(completed);
        var contradictory = evidence(operation, Outcome.DEFINITIVE_FAILURE, UUID.randomUUID().toString());
        for (int attempt = 0; attempt < 2; attempt++) {
            assertThatThrownBy(() -> settle(operation, contradictory)).isInstanceOf(FundingStateConflictException.class);
        }
        assertBalances(800, 0);
        assertThat(entries(operation)).isEqualTo(2);
        assertThat(decisions(operation)).containsExactlyInAnyOrder("APPLIED", "ACKNOWLEDGED", "ACKNOWLEDGED",
                "ACKNOWLEDGED", "CONFLICT");
    }

    @Test
    void providerEvidenceCannotImplicitlyDispatchOrSettleAnUndispatchedWithdrawal() {
        var operation = instruction(FundingType.WITHDRAWAL);
        var unexpected = evidence(operation, Outcome.SUCCESS, UUID.randomUUID().toString());
        assertThatThrownBy(() -> settle(operation, unexpected)).isInstanceOf(FundingStateConflictException.class);
        assertThat(funding.get(userId, operation.reference()).withdrawalState()).isEqualTo(WithdrawalState.AWAITING_DISPATCH);
        assertBalances(1000, 200);
        assertThat(decisions(operation)).containsExactly("CONFLICT");
        assertThat(entries(operation)).isZero();
    }

    @Test
    void rollbackRemovesReceiptAndFinancialEffectsAndAllowsRedelivery() {
        var operation = instruction(FundingType.WITHDRAWAL);
        assertThat(settlement.claimForDispatch(operation.reference())).isTrue();
        var success = evidence(operation, Outcome.SUCCESS, UUID.randomUUID().toString());
        jdbc.execute("""
                ALTER TABLE audit_events ADD CONSTRAINT provider_test_rollback
                CHECK (event_type <> 'WITHDRAWAL_SETTLED') NOT VALID
                """);
        try {
            assertThatThrownBy(() -> settle(operation, success)).isInstanceOf(DataIntegrityViolationException.class);
            assertThat(decisions(operation)).isEmpty();
            assertThat(entries(operation)).isZero();
            assertThat(funding.get(userId, operation.reference()).withdrawalState()).isEqualTo(WithdrawalState.PROCESSING);
            assertBalances(1000, 200);
        } finally {
            jdbc.execute("ALTER TABLE audit_events DROP CONSTRAINT provider_test_rollback");
        }
        assertThat(settle(operation, success).status()).isEqualTo(FundingStatus.COMPLETED);
        assertThat(decisions(operation)).containsExactly("APPLIED");
        assertBalances(800, 0);
    }

    @Test
    void settlementRejectsAnInstructionThatChangesWhileVerificationIsInProgress() {
        var operation = instruction(FundingType.DEPOSIT);
        var event = evidence(operation, Outcome.SUCCESS, UUID.randomUUID().toString());
        var response = new AuthenticatedResponse(event, () -> jdbc.update("""
                UPDATE funding_operations SET merchant_account = 'changed-merchant' WHERE reference = ?
                """, operation.reference()));
        assertThatThrownBy(() -> settlement.acceptEvidence(operation.reference(), response))
                .isInstanceOf(FundingStateConflictException.class);
        assertThat(decisions(operation)).isEmpty();
        assertBalances(1000, 0);
    }

    @Test
    void verificationCanRunWhileWalletIsLockedElsewhereButCannotRunInsideCallerTransaction() throws Exception {
        var operation = instruction(FundingType.DEPOSIT);
        var startedVerification = new CountDownLatch(1);
        try (var executor = Executors.newSingleThreadExecutor()) {
            var future = transactions.execute(status -> {
                jdbc.queryForObject("SELECT id FROM wallets WHERE id = ? FOR UPDATE", Long.class, walletId);
                var event = evidence(operation, Outcome.SUCCESS, UUID.randomUUID().toString());
                var authenticated = new AuthenticatedResponse(event, startedVerification::countDown);
                assertThatThrownBy(() -> settlement.acceptEvidence(operation.reference(), authenticated))
                        .isInstanceOf(IllegalTransactionStateException.class);
                var settlementFuture = executor.submit(() -> settlement.acceptEvidence(operation.reference(), authenticated));
                try {
                    assertThat(startedVerification.await(3, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
                assertThat(settlementFuture.isDone()).isFalse();
                return settlementFuture;
            });
            assertThat(future.get(10, TimeUnit.SECONDS).status()).isEqualTo(FundingStatus.COMPLETED);
        }
    }

    private FundingResponse instruction(FundingType type) {
        var result = funding.request(userId, type, new FundingRequest(200L, UUID.randomUUID().toString(), null));
        jdbc.update("UPDATE funding_operations SET provider_id = ?, merchant_account = 'fixture-merchant' WHERE reference = ?",
                PROVIDER, result.reference());
        return result;
    }

    private Confirmation evidence(FundingResponse operation, Outcome outcome, String eventId) {
        Instant instant = jdbc.queryForObject("""
                SELECT greatest(created_at, dispatched_at) FROM funding_operations WHERE reference = ?
                """, OffsetDateTime.class, operation.reference()).toInstant();
        return new Confirmation("SIM:" + operation.reference(), eventId, operation.amount(), operation.currency(),
                operation.operationType(), "fixture-merchant", instant, Verification.VERIFIED, outcome);
    }

    private FundingResponse settle(FundingResponse operation, Confirmation event) {
        return settlement.acceptEvidence(operation.reference(), new AuthenticatedResponse(event, () -> {}));
    }

    private List<String> decisions(FundingResponse operation) {
        return jdbc.queryForList("SELECT disposition FROM funding_provider_events WHERE operation_reference = ?",
                String.class, operation.reference());
    }

    private long entries(FundingResponse operation) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM funding_ledger_entries j JOIN funding_operations f ON j.operation_id = f.id
                WHERE f.reference = ?
                """, Long.class, operation.reference());
    }

    private void assertBalances(long balance, long held) {
        assertThat(jdbc.queryForMap("SELECT balance, reserved_balance FROM wallets WHERE id = ?", walletId))
                .containsEntry("balance", balance).containsEntry("reserved_balance", held);
    }

    private record RawPayload(Confirmation untrustedFields) implements Evidence {}
    private record AuthenticatedResponse(Confirmation confirmation, Runnable onVerification) implements Evidence {}

    @TestConfiguration(proxyBeanMethods = false)
    static class TestAdapterConfig {
        @Bean
        PaymentProvider fixtureProvider() {
            return new PaymentProvider() {
                @Override public String id() { return PROVIDER; }

                @Override
                public Confirmation verify(Instruction instruction, Evidence evidence) {
                    assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                    if (evidence instanceof AuthenticatedResponse response) {
                        response.onVerification().run();
                        return response.confirmation();
                    }
                    return Confirmation.withoutEvidence(Verification.UNVERIFIED);
                }
            };
        }
    }
}
