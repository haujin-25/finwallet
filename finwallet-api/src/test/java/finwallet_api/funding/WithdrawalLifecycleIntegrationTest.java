package finwallet_api.funding;

import finwallet_api.common.observability.OperationalLog;
import finwallet_api.common.observability.OperationalTracing;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import io.micrometer.core.instrument.MeterRegistry;
import finwallet_api.common.security.JwtService;
import finwallet_api.funding.dto.FundingRequest;
import finwallet_api.funding.dto.FundingResponse;
import finwallet_api.funding.entity.FundingStatus;
import finwallet_api.funding.entity.FundingType;
import finwallet_api.funding.entity.WithdrawalState;
import finwallet_api.funding.provider.PaymentProvider.Scenario;
import finwallet_api.funding.service.FundingService;
import finwallet_api.funding.service.FundingSettlementService;
import finwallet_api.funding.service.FundingStateConflictException;
import finwallet_api.funding.service.WithdrawalSweep;
import finwallet_api.reconciliation.service.LedgerReconciliationService;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "finwallet.deployment-mode=local",
        "server.address=127.0.0.1",
        "finwallet.dev.funding.enabled=true",
        "finwallet.dev.funding.token=integration-test-dev-funding-token"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
class WithdrawalLifecycleIntegrationTest {

    @Autowired private MeterRegistry meters;

    private double transitionCount(String kind, String outcome) {
        var meter = meters.find("finwallet.financial.transitions").tags("kind", kind, "outcome", outcome).counter();
        return meter == null ? 0 : meter.count();
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtService jwt;
    @Autowired private MockMvc mvc;
    @Autowired private FundingService funding;
    @Autowired private FundingSettlementService settlement;
    @Autowired private WithdrawalSweep sweep;
    @Autowired private LedgerReconciliationService reconciliation;
    @Autowired private TransactionTemplate transactions;

    private Account customer;
    private Account admin;

    @BeforeEach
    void createAccounts() {
        customer = account("ROLE_USER");
        admin = account("ROLE_ADMIN");
        var seed = funding.request(customer.userId(), FundingType.DEPOSIT, new FundingRequest(1000L, "seed", null));
        settlement.checkStatus(seed.reference(), Scenario.SUCCESS);
    }

    @AfterEach
    void cleanup() {
        jdbc.update("""
                DELETE FROM audit_events WHERE resource_type = 'FUNDING'
                  AND resource_id IN (SELECT reference FROM funding_operations WHERE wallet_id = ?)
                """, customer.walletId());
        jdbc.update("DELETE FROM audit_events WHERE actor_user_id IN (?, ?)", customer.userId(), admin.userId());
        jdbc.update("DELETE FROM admin_audit_logs WHERE wallet_id = ?", customer.walletId());
        jdbc.update("""
                DELETE FROM funding_ledger_entries WHERE operation_id IN
                    (SELECT id FROM funding_operations WHERE wallet_id = ?)
                """, customer.walletId());
        jdbc.update("DELETE FROM funding_operations WHERE wallet_id = ?", customer.walletId());
        jdbc.update("DELETE FROM wallets WHERE id IN (?, ?)", customer.walletId(), admin.walletId());
        jdbc.update("DELETE FROM users WHERE id IN (?, ?)", customer.userId(), admin.userId());
    }

    @Test
    void expiredUndispatchedHoldIsReleasedOnceEvenWhileFrozenAndCannotSettle() throws Exception {
        var withdrawal = withdraw();
        assertThat(withdrawal.withdrawalState()).isEqualTo(WithdrawalState.AWAITING_DISPATCH);
        change("freeze");
        markDue(withdrawal);

        assertThat(Span.current().getSpanContext().isValid()).isFalse();
        try (var caller = OperationalTracing.start(OperationalLog.Origin.backend,
                OperationalTracing.Operation.http, SpanKind.SERVER, Context.root())) {
            var callerContext = caller.span().getSpanContext();
            sweep.sweep();
            assertThat(Span.current().getSpanContext()).isEqualTo(callerContext);
        }
        assertThat(Span.current().getSpanContext().isValid()).isFalse();
        sweep.sweep();
        assertCancelled(withdrawal);
        assertThat(withdraw()).isEqualTo(current(withdrawal));
        assertThat(settlement.claimForDispatch(withdrawal.reference())).isFalse();
        assertThatThrownBy(() -> settlement.checkStatus(withdrawal.reference(), Scenario.SUCCESS))
                .isInstanceOf(FundingStateConflictException.class);
        assertThat(audits(withdrawal, "WITHDRAWAL_CANCELLED")).isOne();
    }

    @Test
    void cancellationIsOwnerScopedAndIdempotent() throws Exception {
        double reserved = transitionCount("withdrawal", "reserved");
        double cancelled = transitionCount("withdrawal", "cancelled");
        var withdrawal = withdraw();
        String path = "/api/withdrawals/" + withdrawal.reference() + "/cancel";
        mvc.perform(post(path).header("Authorization", admin.bearer())).andExpect(status().isNotFound());
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post(path).header("Authorization", customer.bearer())).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("FAILED"))
                    .andExpect(jsonPath("$.withdrawalState").value("CANCELLED"));
        }
        assertCancelled(withdrawal);
        assertThat(transitionCount("withdrawal", "reserved") - reserved).isEqualTo(1);
        assertThat(transitionCount("withdrawal", "cancelled") - cancelled).isEqualTo(1);
        assertThat(audits(withdrawal, "WITHDRAWAL_CANCELLED")).isOne();
    }

    @Test
    void processingDeadlineEscalatesWithoutReleasingAndLateEvidenceSettlesFrozenWallet() throws Exception {
        double review = transitionCount("withdrawal", "review_required");
        double settled = transitionCount("withdrawal", "settled");
        var withdrawal = withdraw();
        assertThat(settlement.claimForDispatch(withdrawal.reference())).isTrue();
        assertThat(settlement.claimForDispatch(withdrawal.reference())).isFalse();
        assertThat(current(withdrawal).withdrawalState()).isEqualTo(WithdrawalState.PROCESSING);
        change("freeze");
        markDue(withdrawal);
        sweep.sweep();
        sweep.sweep();

        var unknown = current(withdrawal);
        assertThat(unknown.withdrawalState()).isEqualTo(WithdrawalState.UNKNOWN);
        assertThat(unknown.reviewRequiredAt()).isNotNull();
        assertBalances(1000, 200);
        assertThat(reconciliation.reconcile().discrepancies()).isEmpty();
        assertThat(audits(withdrawal, "WITHDRAWAL_REVIEW")).isOne();
        assertThat(settlement.checkStatus(withdrawal.reference(), Scenario.TIMEOUT)).isEqualTo(unknown);
        assertThatThrownBy(() -> settlement.cancel(customer.userId(), withdrawal.reference()))
                .isInstanceOf(FundingStateConflictException.class);

        mvc.perform(get("/api/admin/withdrawals/review").header("Authorization", customer.bearer()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/withdrawals/review").header("Authorization", admin.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].reference").value(withdrawal.reference()))
                .andExpect(jsonPath("$.items[0].withdrawalState").value("UNKNOWN"));

        change("unfreeze");
        assertThat(current(withdrawal)).isEqualTo(unknown);
        assertThat(settlement.claimForDispatch(withdrawal.reference())).isFalse();
        change("freeze");
        var completed = settlement.checkStatus(withdrawal.reference(), Scenario.SUCCESS);
        assertThat(completed.status()).isEqualTo(FundingStatus.COMPLETED);
        assertThat(settlement.checkStatus(withdrawal.reference(), Scenario.SUCCESS)).isEqualTo(completed);
        assertThatThrownBy(() -> settlement.checkStatus(withdrawal.reference(), Scenario.FAILURE))
                .isInstanceOf(FundingStateConflictException.class);
        assertBalances(800, 0);
        assertThat(entries(withdrawal)).isEqualTo(2);
        assertThat(transitionCount("withdrawal", "review_required") - review).isEqualTo(1);
        assertThat(transitionCount("withdrawal", "settled") - settled).isEqualTo(1);
        assertThat(audits(withdrawal, "WITHDRAWAL_SETTLED")).isOne();
        assertThat(reconciliation.reconcile().discrepancies()).isEmpty();
        mvc.perform(get("/api/admin/withdrawals/review").header("Authorization", admin.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }

    @Test
    void freezeBeforeDispatchPausesAnEligibleWithdrawalAndUnfreezeDoesNotDispatchIt() throws Exception {
        var withdrawal = withdraw();
        change("freeze");
        assertThat(settlement.claimForDispatch(withdrawal.reference())).isFalse();
        assertThatThrownBy(() -> settlement.checkStatus(withdrawal.reference(), Scenario.SUCCESS))
                .isInstanceOf(FundingStateConflictException.class);
        assertThat(current(withdrawal).withdrawalState()).isEqualTo(WithdrawalState.AWAITING_DISPATCH);
        assertBalances(1000, 200);
        change("unfreeze");
        assertThat(current(withdrawal).withdrawalState()).isEqualTo(WithdrawalState.AWAITING_DISPATCH);
        assertThat(settlement.claimForDispatch(withdrawal.reference())).isTrue();
    }

    @Test
    void cancellationAndSimulatedSettlementCannotBothWin() throws Exception {
        var withdrawal = withdraw();
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var cancellation = executor.submit(() -> {
                start.await();
                return transition(() -> settlement.cancel(customer.userId(), withdrawal.reference()));
            });
            var confirmation = executor.submit(() -> {
                start.await();
                return transition(() -> settlement.checkStatus(withdrawal.reference(), Scenario.SUCCESS));
            });
            start.countDown();
            assertThat(new boolean[]{cancellation.get(10, TimeUnit.SECONDS), confirmation.get(10, TimeUnit.SECONDS)})
                    .containsExactlyInAnyOrder(true, false);
        }
        if (current(withdrawal).status() == FundingStatus.COMPLETED) {
            assertBalances(800, 0);
            assertThat(entries(withdrawal)).isEqualTo(2);
        } else {
            assertCancelled(withdrawal);
        }
        assertThat(reconciliation.reconcile().discrepancies()).isEmpty();
    }

    @Test
    void workerRetriesALockedWalletAndKeepsTheHoldWhenAuditPersistenceFails() throws Exception {
        var withdrawal = withdraw();
        markDue(withdrawal);
        try (var executor = Executors.newSingleThreadExecutor()) {
            transactions.executeWithoutResult(ignored -> {
                jdbc.queryForObject("SELECT id FROM wallets WHERE id = ? FOR UPDATE", Long.class, customer.walletId());
                try {
                    executor.submit(sweep::sweep).get(5, TimeUnit.SECONDS);
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
            });
        }
        assertBalances(1000, 200);
        jdbc.execute("""
                ALTER TABLE audit_events ADD CONSTRAINT lifecycle_test_reject_cancel
                CHECK (event_type <> 'WITHDRAWAL_CANCELLED') NOT VALID
                """);
        try {
            sweep.sweep();
            assertThat(current(withdrawal).withdrawalState()).isEqualTo(WithdrawalState.AWAITING_DISPATCH);
            assertBalances(1000, 200);
        } finally {
            jdbc.execute("ALTER TABLE audit_events DROP CONSTRAINT lifecycle_test_reject_cancel");
        }
        sweep.sweep();
        assertCancelled(withdrawal);
        assertThat(audits(withdrawal, "WITHDRAWAL_CANCELLED")).isOne();
    }

    private static boolean transition(Runnable operation) {
        try {
            operation.run();
            return true;
        } catch (FundingStateConflictException expected) {
            return false;
        }
    }

    private Account account(String role) {
        String email = UUID.randomUUID() + "@lifecycle.finwallet.test";
        long userId = jdbc.queryForObject("""
                INSERT INTO users (email, password_hash, full_name, role) VALUES (?, 'unused', 'Fixture', ?)
                RETURNING id
                """, Long.class, email, role);
        long walletId = jdbc.queryForObject("INSERT INTO wallets (user_id) VALUES (?) RETURNING id", Long.class, userId);
        return new Account(userId, walletId, "Bearer " + jwt.generateToken(email, userId));
    }

    private FundingResponse withdraw() {
        return funding.request(customer.userId(), FundingType.WITHDRAWAL, new FundingRequest(200L, "withdrawal", null));
    }

    private FundingResponse current(FundingResponse operation) {
        return funding.get(customer.userId(), operation.reference());
    }

    private void markDue(FundingResponse operation) {
        jdbc.update("UPDATE funding_operations SET next_action_at = statement_timestamp() WHERE reference = ?",
                operation.reference());
    }

    private void change(String action) throws Exception {
        mvc.perform(post("/api/admin/wallets/{id}/{action}", customer.walletId(), action)
                        .header("Authorization", admin.bearer()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reason\":\"Review withdrawal\"}"))
                .andExpect(status().isOk());
    }

    private void assertCancelled(FundingResponse withdrawal) {
        assertThat(current(withdrawal).withdrawalState()).isEqualTo(WithdrawalState.CANCELLED);
        assertBalances(1000, 0);
        assertThat(entries(withdrawal)).isZero();
    }

    private void assertBalances(long balance, long reserved) {
        assertThat(jdbc.queryForMap("SELECT balance, reserved_balance FROM wallets WHERE id = ?", customer.walletId()))
                .containsEntry("balance", balance).containsEntry("reserved_balance", reserved);
    }

    private long entries(FundingResponse operation) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM funding_ledger_entries e JOIN funding_operations f ON f.id = e.operation_id
                WHERE f.reference = ?
                """, Long.class, operation.reference());
    }

    private long audits(FundingResponse operation, String type) {
        return jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE resource_id = ? AND event_type = ?",
                Long.class, operation.reference(), type);
    }

    private record Account(long userId, long walletId, String bearer) {}
}
