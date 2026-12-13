package finwallet_api.funding.gateway;

import io.micrometer.core.instrument.MeterRegistry;
import finwallet_api.common.security.JwtService;
import finwallet_api.funding.service.WithdrawalSweep;
import finwallet_api.reconciliation.repository.FundingReconciliationRepository;
import finwallet_gateway.GatewayServer;
import finwallet_gateway.GatewayServer.Scenario;
import finwallet_gateway.protocol.GatewayProtocol;
import finwallet_gateway.protocol.GatewayProtocol.Event;
import finwallet_gateway.protocol.GatewayProtocol.Payment;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "finwallet.deployment-mode=local", "finwallet.gateway.enabled=true", "finwallet.gateway.dispatch-delay=PT1H",
        "server.address=127.0.0.1"
})
class ExternalGatewayIntegrationTest {

    private static final String API = "Gateway-Initiation-Test-Secret-Only";
    private static final String WEBHOOK = "Gateway-Signature-Test-Secret-Only";
    private static final String MERCHANT = "TEST_MERCHANT";
    private static final int GATEWAY_PORT = availablePort();

    @LocalServerPort private int port;
    @Value("${spring.datasource.url}") private String database;
    @Value("${spring.datasource.username}") private String username;
    @Value("${spring.datasource.password:}") private String password;
    @Autowired private MeterRegistry meters;

    private double transitionCount(String kind, String outcome) {
        var meter = meters.find("finwallet.financial.transitions").tags("kind", kind, "outcome", outcome).counter();
        return meter == null ? 0 : meter.count();
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtService jwt;
    @Autowired private GatewayDispatch dispatch;
    @Autowired private WithdrawalSweep sweep;
    @Autowired private FundingReconciliationRepository localReconciliation;

    private final AtomicReference<Scenario> scenario = new AtomicReference<>(Scenario.SUCCESS);
    private DriverManagerDataSource providerSource;
    private JdbcTemplate providerDb;
    private GatewayServer gateway;
    private HttpClient client;
    private String schema;
    private Account customer;
    private Account admin;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        properties.add("finwallet.gateway.base-url", () -> "http://127.0.0.1:" + GATEWAY_PORT);
        properties.add("finwallet.gateway.merchant", () -> MERCHANT);
        properties.add("finwallet.gateway.api-secret", () -> API);
        properties.add("finwallet.gateway.webhook-secret", () -> WEBHOOK);
    }

    @BeforeEach
    void startGatewayAndCreateFixtures() throws Exception {
        schema = "gateway_test_" + UUID.randomUUID().toString().replace("-", "");
        String scopedUrl = database + (database.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        providerSource = new DriverManagerDataSource(scopedUrl, username, password);
        Flyway.configure().dataSource(providerSource).schemas(schema).defaultSchema(schema)
                .locations("classpath:gateway/db/migration").load().migrate();
        providerDb = new JdbcTemplate(providerSource);
        startGateway();
        client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        customer = account("ROLE_USER");
        admin = account("ROLE_ADMIN");
    }

    @Test
    void trustsCorrelationOnlyOnAuthenticatedGatewayRequests() throws Exception {
        String correlation = UUID.randomUUID().toString();
        for (String credential : new String[]{API, "synthetic-invalid"}) {
            var response = send(HttpRequest.newBuilder(gateway("/payments/missing"))
                    .header("Authorization", "Bearer " + credential)
                    .header("X-Correlation-ID", correlation).GET().build());
            String requestId = response.headers().firstValue("X-Request-ID").orElseThrow();
            assertThat(requestId).isNotEqualTo(correlation);
            assertThat(response.statusCode()).isEqualTo(credential.equals(API) ? 204 : 401);
            assertThat(response.headers().firstValue("X-Correlation-ID").orElseThrow())
                    .isEqualTo(credential.equals(API) ? correlation : requestId);
        }
        var external = send(HttpRequest.newBuilder(backend("/api/wallet"))
                .header("X-Request-ID", correlation).header("X-Correlation-ID", correlation).GET().build());
        assertThat(external.headers().firstValue("X-Request-ID")).isPresent()
                .hasValueSatisfying(id -> {
                    assertThat(id).isNotEqualTo(correlation);
                    assertThat(external.headers().firstValue("X-Correlation-ID")).contains(id);
                });
    }

    @AfterEach
    void cleanup() {
        if (gateway != null) {
            gateway.close();
        }
        if (client != null) {
            client.close();
        }
        if (customer != null && admin != null) {
            jdbc.update("""
                    DELETE FROM funding_provider_events WHERE operation_reference IN
                        (SELECT reference FROM funding_operations WHERE wallet_id = ?)
                    """, customer.walletId());
            jdbc.update("""
                    DELETE FROM audit_events WHERE resource_type = 'FUNDING' AND resource_id IN
                        (SELECT reference FROM funding_operations WHERE wallet_id = ?)
                    """, customer.walletId());
            jdbc.update("""
                    DELETE FROM funding_ledger_entries WHERE operation_id IN
                        (SELECT id FROM funding_operations WHERE wallet_id = ?)
                    """, customer.walletId());
            jdbc.update("DELETE FROM funding_operations WHERE wallet_id = ?", customer.walletId());
            jdbc.update("""
                    DELETE FROM ledger_entries WHERE transfer_id IN
                        (SELECT id FROM transfers WHERE sender_wallet_id = ?)
                    """, customer.walletId());
            jdbc.update("DELETE FROM transfers WHERE sender_wallet_id = ?", customer.walletId());
            jdbc.update("DELETE FROM wallets WHERE id IN (?, ?)", customer.walletId(), admin.walletId());
            jdbc.update("DELETE FROM users WHERE id IN (?, ?)", customer.userId(), admin.userId());
        }
        if (schema != null) {
            jdbc.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    @Test
    void duplicateInitiationAndDeliveryCreateOnePaymentAndOneBalancedPosting() throws Exception {
        double settled = transitionCount("deposit", "settled");
        double replayed = transitionCount("deposit", "replayed");
        var duplicates = meters.counter("finwallet.provider.receipts", "outcome", "duplicate");
        double initialDuplicates = duplicates.count();
        scenario.set(Scenario.DUPLICATE);
        String reference = fund("deposits", 1000, "deposit");
        assertThat(fund("deposits", 1000, "deposit")).isEqualTo(reference);
        dispatch.dispatchDue();
        assertThat(paymentCount()).isOne();

        // Simulate a lost local acknowledgment. A second HTTP submission replays the durable instruction.
        jdbc.update("""
                UPDATE funding_operations SET gateway_acknowledged_at = NULL, gateway_next_attempt_at = NULL
                WHERE reference = ?
                """, reference);
        dispatch.dispatchDue();
        assertThat(paymentCount()).isOne();
        var altered = new Payment(providerReference(reference), reference, 1001, "MYR", "DEPOSIT", MERCHANT, reference);
        assertThat(initiate(altered, "wrong-secret").statusCode()).isEqualTo(401);
        assertThat(initiate(altered, API).statusCode()).isEqualTo(409);
        Thread.sleep(50);
        gateway.deliverDue();
        assertBalances(1000, 0);
        assertThat(journalLegs(reference)).isEqualTo(2);
        assertActivity("DEPOSIT", reference, "INCOMING");
        assertThat(receipts(reference)).containsExactly("APPLIED");
        assertThat(transitionCount("deposit", "settled") - settled).isEqualTo(1);
        assertThat(transitionCount("deposit", "replayed") - replayed).isEqualTo(1);
        assertThat(duplicates.count() - initialDuplicates).isEqualTo(1);
        assertThat(providerDb.queryForObject("SELECT count(*) FROM gateway_webhook_outbox WHERE delivered_at IS NOT NULL",
                Long.class)).isEqualTo(2);
    }

    private void assertActivity(String type, String reference, String direction) throws Exception {
        var response = send(HttpRequest.newBuilder(backend("/api/wallets/me/activity?size=1&type=" + type))
                .header("Authorization", customer.bearer()).GET().build());
        assertThat(response.statusCode()).isEqualTo(200);
        var activity = GatewayProtocol.JSON.readTree(response.body());
        assertThat(activity.path("hasNext").asBoolean()).isFalse();
        var item = activity.path("items").get(0);
        assertThat(item.path("reference").asString()).isEqualTo(reference);
        assertThat(item.path("operationType").asString()).isEqualTo(type);
        assertThat(item.path("direction").asString()).isEqualTo(direction);
        assertThat(item.path("status").asString()).isEqualTo("COMPLETED");
        assertThat(item.path("amount").asLong()).isEqualTo(1000);
    }

    @Test
    void definitiveFailureReleasesWithdrawalOnlyOnce() throws Exception {
        seed();
        scenario.set(Scenario.FAILURE);
        String reference = fund("withdrawals", 200, "failed-withdrawal");
        dispatch.dispatchDue();
        assertBalances(1000, 200);
        gateway.deliverDue();
        assertThat(status(reference)).isEqualTo("FAILED");
        assertBalances(1000, 0);
        assertThat(journalLegs(reference)).isZero();
        assertThat(reconcile(reference, admin).statusCode()).isEqualTo(200);
        assertBalances(1000, 0);
        assertThat(receipts(reference)).containsExactly("APPLIED");
    }

    @Test
    void signedBodyMustBeFreshWellFormedAndMatchTheInstruction() throws Exception {
        String reference = fund("deposits", 200, "forgery");
        dispatch.dispatchDue();
        byte[] body = gatewayEvidence(reference);
        String timestamp = now();
        assertThat(webhook(body, timestamp, GatewayProtocol.sign(API, timestamp, body)).statusCode()).isEqualTo(401);
        String expired = Long.toString(Instant.now().minusSeconds(301).getEpochSecond());
        assertThat(webhook(body, expired, GatewayProtocol.sign(WEBHOOK, expired, body)).statusCode()).isEqualTo(401);
        assertThat(signedWebhook("{".getBytes(StandardCharsets.UTF_8)).statusCode()).isEqualTo(400);

        var event = GatewayProtocol.JSON.readValue(body, Event.class);
        for (Event changed : List.of(
                new Event(event.provider(), event.eventId(), reference, event.transactionReference(), 201,
                        event.currency(), event.direction(), event.merchantAccount(), event.occurredAt(), event.outcome()),
                new Event(event.provider(), event.eventId(), reference, event.transactionReference(), 200,
                        "USD", event.direction(), event.merchantAccount(), event.occurredAt(), event.outcome()))) {
            assertThat(signedWebhook(GatewayProtocol.JSON.writeValueAsBytes(changed)).statusCode()).isEqualTo(409);
        }
        assertThat(receipts(reference)).isEmpty();
        assertBalances(0, 0);
        gateway.deliverDue();
        assertBalances(200, 0);
    }

    @Test
    void delayedConfirmationCanSettleAnUnknownWithdrawalWithoutAnotherDispatch() throws Exception {
        seed();
        scenario.set(Scenario.DELAYED);
        String reference = fund("withdrawals", 200, "delayed");
        dispatch.dispatchDue();
        expire(reference);
        assertThat(phase(reference)).isEqualTo("UNKNOWN");
        assertBalances(1000, 200);
        awaitEvidence(reference);
        gateway.deliverDue();
        assertThat(status(reference)).isEqualTo("COMPLETED");
        assertBalances(800, 0);
        assertThat(journalLegs(reference)).isEqualTo(2);
    }

    @Test
    void timeoutRetainsHoldAndReconciliationCanRecoverASeparateMissedWebhook() throws Exception {
        seed();
        scenario.set(Scenario.TIMEOUT);
        String unknown = fund("withdrawals", 200, "timeout");
        dispatch.dispatchDue();
        expire(unknown);
        assertThat(reconcile(unknown, customer).statusCode()).isEqualTo(403);
        assertThat(reconcile(unknown, admin).statusCode()).isEqualTo(202);
        assertThat(phase(unknown)).isEqualTo("UNKNOWN");
        assertBalances(1000, 200);

        scenario.set(Scenario.SUCCESS);
        String missed = fund("withdrawals", 300, "missed-webhook");
        dispatch.dispatchDue();
        expire(missed);
        assertThat(reconcile(missed, admin).statusCode()).isEqualTo(200);
        gateway.deliverDue();
        assertThat(status(missed)).isEqualTo("COMPLETED");
        assertBalances(700, 200);
        assertThat(receipts(missed)).containsExactly("APPLIED");
    }

    @Test
    void concurrentSignedRedeliveryPostsOnlyOneJournalPair() throws Exception {
        String reference = fund("deposits", 300, "concurrent");
        dispatch.dispatchDue();
        byte[] body = gatewayEvidence(reference);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                start.await();
                return signedWebhook(body).statusCode();
            });
            var second = executor.submit(() -> {
                start.await();
                return signedWebhook(body).statusCode();
            });
            start.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(204);
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(204);
        }
        assertThat(journalLegs(reference)).isEqualTo(2);
        assertBalances(300, 0);
    }

    @ParameterizedTest
    @EnumSource(value = Scenario.class, names = {"OUT_OF_ORDER", "CONFLICT"})
    void simulatorCanDeliverOlderOrContradictoryEvents(Scenario selected) throws Exception {
        scenario.set(selected);
        String reference = fund("deposits", 200, "sequence");
        dispatch.dispatchDue();
        Thread.sleep(50);
        gateway.deliverDue();
        assertThat(receipts(reference)).containsExactlyInAnyOrder("APPLIED",
                selected == Scenario.CONFLICT ? "CONFLICT" : "ACKNOWLEDGED");
        assertBalances(200, 0);
        assertThat(journalLegs(reference)).isEqualTo(2);
    }

    @Test
    void gatewayRetriesAfterFinWalletRollsBackSettlement() throws Exception {
        seed();
        String reference = fund("withdrawals", 200, "retry");
        dispatch.dispatchDue();
        jdbc.execute("""
                ALTER TABLE audit_events ADD CONSTRAINT gateway_test_fail_settlement
                CHECK (event_type <> 'WITHDRAWAL_SETTLED') NOT VALID
                """);
        try {
            gateway.deliverDue();
            assertThat(receipts(reference)).isEmpty();
            assertThat(journalLegs(reference)).isZero();
            assertBalances(1000, 200);
            assertThat(attempts(reference)).isOne();
        } finally {
            jdbc.execute("ALTER TABLE audit_events DROP CONSTRAINT gateway_test_fail_settlement");
        }
        gateway.close();
        startGateway();
        Thread.sleep(75);
        gateway.deliverDue();
        assertThat(attempts(reference)).isEqualTo(2);
        assertThat(status(reference)).isEqualTo("COMPLETED");
        assertThat(journalLegs(reference)).isEqualTo(2);
        assertBalances(800, 0);
    }

    @Test
    void fullDepositRefundAppendsCompensationAndDeduplicatesSignedDelivery() throws Exception {
        String original = seedDeposit();
        scenario.set(Scenario.DUPLICATE);
        String reference = refund(original, 1000, "full");
        assertBalances(1000, 1000);
        dispatch.dispatchDue();
        assertThat(refundComparison(reference)).isEqualTo("PROVIDER_OUTCOME_NOT_APPLIED");
        byte[] body = gatewayEvidence(reference);
        var event = GatewayProtocol.JSON.readValue(body, Event.class);
        var wrongOriginal = new Event(event.provider(), event.eventId(), event.instructionReference(),
                event.transactionReference(), event.amount(), event.currency(), event.direction(), event.merchantAccount(),
                event.occurredAt(), event.outcome(), "GWS:wrong-parent");
        assertThat(signedWebhook(GatewayProtocol.JSON.writeValueAsBytes(wrongOriginal)).statusCode()).isEqualTo(409);
        var replay = new Payment(providerReference(reference), reference, 1000, "MYR", "WITHDRAWAL",
                MERCHANT, reference, providerReference(original));
        assertThat(initiate(replay, API).statusCode()).isEqualTo(202);
        var excess = new Payment("extra-provider-ref", "extra-refund", 1, "MYR", "WITHDRAWAL",
                MERCHANT, "extra-key", providerReference(original));
        assertThat(initiate(excess, API).statusCode()).isEqualTo(409);
        Thread.sleep(50);
        gateway.deliverDue();
        assertBalances(0, 0);
        assertThat(journalLegs(original)).isEqualTo(2);
        assertThat(journalLegs(reference)).isEqualTo(2);
        assertThat(receipts(reference)).containsExactly("APPLIED");
        assertActivity("REFUND", reference, "OUTGOING");
        assertThat(refundComparison(reference)).isEqualTo("MATCH");
        assertThat(localReconciliation.findRefundDiscrepancies()).noneMatch(item -> item.walletId() == customer.walletId());
        jdbc.update("""
                UPDATE funding_provider_events SET original_provider_reference = 'wrong-local-link'
                WHERE operation_reference = ?
                """, reference);
        assertThat(localReconciliation.findRefundDiscrepancies()).anyMatch(item ->
                item.walletId() == customer.walletId() && item.detail().contains(reference));
    }

    @Test
    void multiplePartialRefundsAreCappedAcrossBothPendingAndCompletedAmounts() throws Exception {
        String original = seedDeposit();
        seedWithKey("additional-funds", 500);
        String first = refund(original, 400, "partial-one");
        dispatch.dispatchDue();
        gateway.deliverDue();
        assertBalances(1100, 0);

        String second = refund(original, 600, "partial-two");
        assertThat(refund(original, 600, "partial-two")).isEqualTo(second);
        assertThat(refundRequest(original, 1, "over", customer, false).statusCode()).isEqualTo(409);
        assertThat(refundRequest(original, 601, "partial-two", customer, false).statusCode()).isEqualTo(409);
        assertBalances(1100, 600);
        dispatch.dispatchDue();
        gateway.deliverDue();
        assertBalances(500, 0);
        assertThat(journalLegs(first)).isEqualTo(2);
        assertThat(journalLegs(second)).isEqualTo(2);
    }

    @Test
    void concurrentCustomerRequestsSerializeTheCapAndIdempotentRetries() throws Exception {
        String original = seedDeposit();
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(3)) {
            var first = executor.submit(() -> {
                start.await();
                return refundRequest(original, 600, "concurrent-refund", customer, false);
            });
            var replay = executor.submit(() -> {
                start.await();
                return refundRequest(original, 600, "concurrent-refund", customer, false);
            });
            start.countDown();
            var accepted = first.get(10, TimeUnit.SECONDS);
            var duplicate = replay.get(10, TimeUnit.SECONDS);
            assertThat(accepted.statusCode()).isEqualTo(201);
            assertThat(duplicate.statusCode()).isEqualTo(201);
            assertThat(reference(accepted)).isEqualTo(reference(duplicate));
            var rest = executor.submit(() -> refundRequest(original, 400, "remaining", customer, false));
            var excess = executor.submit(() -> refundRequest(original, 401, "over-cap", customer, false));
            assertThat(rest.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(201);
            assertThat(excess.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(409);
        }
        assertBalances(1000, 1000);
        dispatch.dispatchDue();
        gateway.deliverDue();
        assertThat(providerDb.queryForObject("SELECT count(*) FROM gateway_payments WHERE original_transaction_reference = ?",
                Long.class, providerReference(original))).isEqualTo(2);
        assertBalances(0, 0);
    }

    @Test
    void refundAndTransferCannotBothSpendTheSameAvailableBalance() throws Exception {
        String original = seedDeposit();
        String recipient = jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, admin.userId());
        byte[] transfer = ("{\"amount\":600,\"recipientEmail\":\"%s\",\"idempotencyKey\":\"race\"}"
                .formatted(recipient)).getBytes(StandardCharsets.UTF_8);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var refund = executor.submit(() -> {
                start.await();
                return refundRequest(original, 600, "race", customer, false).statusCode();
            });
            var payment = executor.submit(() -> {
                start.await();
                return send(jsonPost(backend("/api/transfers"), transfer)
                        .header("Authorization", customer.bearer()).build()).statusCode();
            });
            start.countDown();
            assertThat(List.of(refund.get(10, TimeUnit.SECONDS), payment.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(201, 422);
        }
        assertThat(jdbc.queryForObject("SELECT balance - reserved_balance FROM wallets WHERE id = ?",
                Long.class, customer.walletId())).isEqualTo(400);
    }

    @Test
    void definitiveRefundFailureFreesBothHoldAndRefundCapacity() throws Exception {
        String original = seedDeposit();
        scenario.set(Scenario.FAILURE);
        String failed = refund(original, 1000, "failed-refund");
        dispatch.dispatchDue();
        gateway.deliverDue();
        assertThat(refundStatus(failed)).isEqualTo("FAILED");
        assertThat(journalLegs(failed)).isZero();
        assertBalances(1000, 0);

        scenario.set(Scenario.SUCCESS);
        String retried = refund(original, 1000, "new-refund");
        dispatch.dispatchDue();
        gateway.deliverDue();
        assertThat(refundStatus(retried)).isEqualTo("COMPLETED");
        assertBalances(0, 0);
    }

    @Test
    void refundRespectsAvailableFundsFreezeAndStrictMinorUnits() throws Exception {
        String original = seedDeposit();
        fund("withdrawals", 700, "other-hold");
        assertThat(refundRequest(original, 301, "too-much-available", customer, false).statusCode()).isEqualTo(422);
        assertThat(send(jsonPost(backend("/api/funding/" + original + "/refunds"),
                        "{\"amount\":1.5,\"idempotencyKey\":\"fractional\"}".getBytes(StandardCharsets.UTF_8))
                .header("Authorization", customer.bearer()).build()).statusCode()).isEqualTo(400);
        jdbc.update("UPDATE wallets SET status = 'FROZEN' WHERE id = ?", customer.walletId());
        assertThat(refundRequest(original, 1, "frozen", customer, false).statusCode()).isEqualTo(409);
        assertThat(refundRequest(original, 1, "another-owner", admin, false).statusCode()).isEqualTo(404);
        assertBalances(1000, 700);
    }

    @Test
    void payoutReturnIsAnAdminCreditAndPreservesOriginalWithdrawalEntries() throws Exception {
        seed();
        String payout = fund("withdrawals", 600, "payout-return-original");
        dispatch.dispatchDue();
        gateway.deliverDue();
        assertBalances(400, 0);
        assertThat(refundRequest(payout, 250, "return", customer, true).statusCode()).isEqualTo(403);
        var accepted = refundRequest(payout, 250, "return", admin, true);
        assertThat(accepted.statusCode()).isEqualTo(201);
        String reference = reference(accepted);
        assertThat(GatewayProtocol.JSON.readTree(accepted.body()).get("kind").asString()).isEqualTo("PAYOUT_RETURN");
        jdbc.update("UPDATE wallets SET status = 'FROZEN' WHERE id = ?", customer.walletId());
        dispatch.dispatchDue();
        assertThat(refundStatus(reference)).isEqualTo("REQUESTED");
        assertThat(providerDb.queryForObject("SELECT count(*) FROM gateway_payments WHERE original_transaction_reference = ?",
                Long.class, providerReference(payout))).isZero();
        jdbc.update("UPDATE wallets SET status = 'ACTIVE' WHERE id = ?", customer.walletId());
        dispatch.dispatchDue();
        jdbc.update("UPDATE wallets SET status = 'FROZEN' WHERE id = ?", customer.walletId());
        gateway.deliverDue();
        assertBalances(650, 0);
        assertThat(journalLegs(payout)).isEqualTo(2);
        assertThat(journalLegs(reference)).isEqualTo(2);
        assertThat(refundComparison(reference)).isEqualTo("MATCH");
    }

    @Test
    void uncertainRefundKeepsTheReservationAndLateSuccessCanSettle() throws Exception {
        String original = seedDeposit();
        scenario.set(Scenario.TIMEOUT);
        String unknown = refund(original, 200, "timeout-refund");
        dispatch.dispatchDue();
        expire(unknown);
        assertThat(refundStatus(unknown)).isEqualTo("UNKNOWN");
        assertThat(refundComparison(unknown)).isEqualTo("NO_PROVIDER_OUTCOME");
        assertBalances(1000, 200);

        scenario.set(Scenario.DELAYED);
        String late = refund(original, 500, "late-refund");
        dispatch.dispatchDue();
        expire(late);
        assertThat(refundStatus(late)).isEqualTo("UNKNOWN");
        assertBalances(1000, 700);
        awaitEvidence(late);
        gateway.deliverDue();
        assertThat(refundStatus(late)).isEqualTo("COMPLETED");
        assertBalances(500, 200);
    }

    @Test
    void contradictoryRefundEvidenceCannotUndoPosting() throws Exception {
        String original = seedDeposit();
        scenario.set(Scenario.CONFLICT);
        String reference = refund(original, 200, "conflicting-refund");
        dispatch.dispatchDue();
        Thread.sleep(50);
        gateway.deliverDue();
        assertThat(refundStatus(reference)).isEqualTo("COMPLETED");
        assertThat(receipts(reference)).containsExactlyInAnyOrder("APPLIED", "CONFLICT");
        assertThat(refundReconciliation(reference).get("conflictingEvidence").asBoolean()).isTrue();
        assertBalances(800, 0);
        assertThat(journalLegs(reference)).isEqualTo(2);
    }

    @Test
    void refundRollbackRetainsReservationAndCanRetryTheSameEvidence() throws Exception {
        double settled = transitionCount("refund", "settled");
        double rolledBack = transitionCount("refund", "rolled_back");
        String original = seedDeposit();
        String reference = refund(original, 200, "rollback-refund");
        dispatch.dispatchDue();
        jdbc.execute("""
                ALTER TABLE audit_events ADD CONSTRAINT gateway_refund_rollback_test
                CHECK (event_type <> 'REFUND_SETTLED') NOT VALID
                """);
        try {
            gateway.deliverDue();
            assertThat(receipts(reference)).isEmpty();
            assertThat(journalLegs(reference)).isZero();
            assertBalances(1000, 200);
            assertThat(transitionCount("refund", "settled")).isEqualTo(settled);
            assertThat(transitionCount("refund", "rolled_back") - rolledBack).isEqualTo(1);
        } finally {
            jdbc.execute("ALTER TABLE audit_events DROP CONSTRAINT gateway_refund_rollback_test");
        }
        Thread.sleep(75);
        gateway.deliverDue();
        assertThat(attempts(reference)).isEqualTo(2);
        assertThat(refundStatus(reference)).isEqualTo("COMPLETED");
        assertThat(journalLegs(reference)).isEqualTo(2);
        assertBalances(800, 0);
        assertThat(transitionCount("refund", "settled") - settled).isEqualTo(1);
    }

    private String seedDeposit() throws Exception {
        return seedWithKey("seed", 1000);
    }

    private String seedWithKey(String key, long amount) throws Exception {
        String deposit = fund("deposits", amount, key);
        dispatch.dispatchDue();
        gateway.deliverDue();
        assertThat(status(deposit)).isEqualTo("COMPLETED");
        return deposit;
    }

    private String refund(String original, long amount, String key) throws Exception {
        var response = refundRequest(original, amount, key, customer, false);
        assertThat(response.statusCode()).isEqualTo(201);
        return reference(response);
    }

    private HttpResponse<byte[]> refundRequest(String original, long amount, String key, Account actor,
                                                boolean adminRoute) throws Exception {
        String path = (adminRoute ? "/api/admin/funding/" : "/api/funding/") + original + "/refunds";
        return send(jsonPost(backend(path), ("{\"amount\":%d,\"idempotencyKey\":\"%s\"}"
                .formatted(amount, key)).getBytes(StandardCharsets.UTF_8)).header("Authorization", actor.bearer()).build());
    }

    private static String reference(HttpResponse<byte[]> result) {
        return GatewayProtocol.JSON.readTree(result.body()).get("reference").asString();
    }

    private String refundStatus(String reference) throws Exception {
        var response = send(HttpRequest.newBuilder(backend("/api/refunds/" + reference))
                .timeout(Duration.ofSeconds(5)).header("Authorization", customer.bearer()).GET().build());
        assertThat(response.statusCode()).isEqualTo(200);
        return GatewayProtocol.JSON.readTree(response.body()).get("status").asString();
    }

    private String refundComparison(String reference) throws Exception {
        return refundReconciliation(reference).get("comparison").asString();
    }

    private tools.jackson.databind.JsonNode refundReconciliation(String reference) throws Exception {
        var response = send(HttpRequest.newBuilder(backend("/api/admin/refunds/" + reference + "/reconciliation"))
                .timeout(Duration.ofSeconds(5)).header("Authorization", admin.bearer()).GET().build());
        assertThat(response.statusCode()).isEqualTo(200);
        return GatewayProtocol.JSON.readTree(response.body());
    }

    private void startGateway() throws IOException {
        gateway = new GatewayServer(providerSource, new InetSocketAddress("127.0.0.1", GATEWAY_PORT),
                backend("/api/webhooks/gateway"), MERCHANT, API, WEBHOOK, scenario::get,
                Duration.ofSeconds(1), Duration.ofMillis(50), 3);
        gateway.start(false);
    }

    private void seed() throws Exception {
        seedDeposit();
    }

    private String fund(String direction, long amount, String key) throws Exception {
        var response = send(jsonPost(backend("/api/" + direction),
                ("{\"amount\":%d,\"idempotencyKey\":\"%s\"}".formatted(amount, key)).getBytes(StandardCharsets.UTF_8))
                .header("Authorization", customer.bearer()).build());
        assertThat(response.statusCode()).isEqualTo(201);
        return GatewayProtocol.JSON.readTree(response.body()).get("reference").asString();
    }

    private String status(String reference) {
        return jdbc.queryForObject("SELECT status FROM funding_operations WHERE reference = ?", String.class, reference);
    }

    private String phase(String reference) {
        return jdbc.queryForObject("SELECT withdrawal_state FROM funding_operations WHERE reference = ?",
                String.class, reference);
    }

    private String providerReference(String reference) {
        return jdbc.queryForObject("SELECT provider_reference FROM funding_operations WHERE reference = ?",
                String.class, reference);
    }

    private void expire(String reference) {
        jdbc.update("UPDATE funding_operations SET next_action_at = clock_timestamp() WHERE reference = ?", reference);
        sweep.sweep();
    }

    private void awaitEvidence(String reference) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (lookup(reference).statusCode() == 200) {
                return;
            }
            Thread.sleep(25);
        }
        throw new AssertionError("Delayed gateway evidence did not become available");
    }

    private HttpResponse<byte[]> reconcile(String reference, Account account) throws Exception {
        return send(HttpRequest.newBuilder(backend("/api/admin/funding/" + reference + "/gateway-reconcile"))
                .timeout(Duration.ofSeconds(5)).header("Authorization", account.bearer())
                .POST(HttpRequest.BodyPublishers.noBody()).build());
    }

    private HttpResponse<byte[]> initiate(Payment payment, String secret) throws Exception {
        return send(jsonPost(gateway(payment.originalTransactionReference() == null ? "/payments" : "/refunds"),
                        GatewayProtocol.JSON.writeValueAsBytes(payment))
                .header("Authorization", "Bearer " + secret).build());
    }

    private byte[] gatewayEvidence(String reference) throws Exception {
        var response = lookup(reference);
        assertThat(response.statusCode()).isEqualTo(200);
        return response.body();
    }

    private HttpResponse<byte[]> lookup(String reference) throws Exception {
        return send(HttpRequest.newBuilder(gateway("/payments/" + providerReference(reference)))
                .timeout(Duration.ofSeconds(5)).header("Authorization", "Bearer " + API).GET().build());
    }

    private HttpResponse<byte[]> signedWebhook(byte[] body) throws Exception {
        String timestamp = now();
        return webhook(body, timestamp, GatewayProtocol.sign(WEBHOOK, timestamp, body));
    }

    private HttpResponse<byte[]> webhook(byte[] body, String timestamp, String signature) throws Exception {
        return send(jsonPost(backend("/api/webhooks/gateway"), body)
                .header(GatewayProtocol.TIMESTAMP, timestamp).header(GatewayProtocol.SIGNATURE, signature).build());
    }

    private HttpResponse<byte[]> send(HttpRequest request) throws IOException, InterruptedException {
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray());
    }

    private static HttpRequest.Builder jsonPost(URI url, byte[] body) {
        return HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(5)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body));
    }

    private URI backend(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private static URI gateway(String path) {
        return URI.create("http://127.0.0.1:" + GATEWAY_PORT + path);
    }

    private static int availablePort() {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static String now() {
        return Long.toString(Instant.now().getEpochSecond());
    }

    private Account account(String role) {
        String email = UUID.randomUUID() + "@gateway.finwallet.test";
        long userId = jdbc.queryForObject("""
                INSERT INTO users (email, password_hash, full_name, role) VALUES (?, 'unused', 'Gateway Fixture', ?)
                RETURNING id
                """, Long.class, email, role);
        long walletId = jdbc.queryForObject("INSERT INTO wallets (user_id) VALUES (?) RETURNING id", Long.class, userId);
        return new Account(userId, walletId, "Bearer " + jwt.generateToken(email, userId));
    }

    private void assertBalances(long posted, long held) {
        assertThat(jdbc.queryForMap("SELECT balance, reserved_balance FROM wallets WHERE id = ?", customer.walletId()))
                .containsEntry("balance", posted).containsEntry("reserved_balance", held);
    }

    private long paymentCount() {
        return providerDb.queryForObject("SELECT count(*) FROM gateway_payments", Long.class);
    }

    private int attempts(String reference) {
        return providerDb.queryForObject("""
                SELECT attempts FROM gateway_webhook_outbox WHERE transaction_reference = ?
                """, Integer.class, providerReference(reference));
    }

    private long journalLegs(String reference) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM funding_ledger_entries l JOIN funding_operations f ON l.operation_id = f.id
                WHERE f.reference = ?
                """, Long.class, reference);
    }

    private List<String> receipts(String reference) {
        return jdbc.queryForList("SELECT disposition FROM funding_provider_events WHERE operation_reference = ?",
                String.class, reference);
    }

    private record Account(long userId, long walletId, String bearer) {}
}
