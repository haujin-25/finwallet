package finwallet_api.audit;

import finwallet_api.common.security.JwtService;
import finwallet_api.transfer.dto.TransferRequest;
import finwallet_api.transfer.service.TransferService;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "finwallet.auth.rate-limit.namespace=audit-tests")
@AutoConfigureMockMvc
class AuditEventIntegrationTest {

    private static final String EVENTS = "/api/admin/audit-events";
    private static final String PASSWORD = "audit-test-password";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtService jwt;
    @Autowired private PasswordEncoder passwords;
    @Autowired private TransactionTemplate transactions;
    @Autowired private TransferService transfers;

    private Account sender;
    private Account recipient;
    private Account admin;

    @BeforeEach
    void setUp() {
        String hash = passwords.encode(PASSWORD);
        sender = account("ROLE_USER", hash, 1000);
        recipient = account("ROLE_USER", hash, 0);
        admin = account("ROLE_ADMIN", hash, 0);
    }

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM audit_events WHERE actor_user_id IN (?, ?, ?)", sender.id(), recipient.id(), admin.id());
        jdbc.update("DELETE FROM admin_audit_logs WHERE administrator_user_id = ?", admin.id());
        jdbc.update("DELETE FROM ledger_entries WHERE wallet_id IN (?, ?)", sender.walletId(), recipient.walletId());
        jdbc.update("DELETE FROM transfers WHERE sender_wallet_id = ?", sender.walletId());
        jdbc.update("DELETE FROM wallets WHERE id IN (?, ?, ?)", sender.walletId(), recipient.walletId(), admin.walletId());
        jdbc.update("DELETE FROM users WHERE id IN (?, ?, ?)", sender.id(), recipient.id(), admin.id());
    }

    @Test
    void successfulAndFailedLoginPersistWithSafeMetadata() throws Exception {
        OffsetDateTime from = OffsetDateTime.now().minusMinutes(1);
        UUID success = requestId(login(PASSWORD).andExpect(status().isOk()));
        UUID failure = requestId(login("deliberately-wrong-secret").andExpect(status().isUnauthorized()));
        try {
            assertThat(event(success)).containsEntry("event_type", "LOGIN").containsEntry("outcome", "SUCCESS")
                    .containsEntry("actor_user_id", sender.id()).containsEntry("resource_id", Long.toString(sender.id()))
                    .containsEntry("metadata", "{}");
            assertThat(event(failure)).containsEntry("outcome", "FAILURE")
                    .containsEntry("actor_user_id", null).containsEntry("resource_id", null)
                    .containsEntry("metadata", "{\"reason\": \"INVALID_CREDENTIALS\"}");

            mvc.perform(get(EVENTS).header("Authorization", admin.bearer())
                            .param("eventType", "LOGIN").param("resourceType", "ACCOUNT")
                            .param("resourceId", Long.toString(sender.id())).param("size", "1")
                            .param("from", from.toString()).param("to", OffsetDateTime.now().plusMinutes(1).toString()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                    .andExpect(jsonPath("$.items[0].correlationId").value(success.toString()))
                    .andExpect(jsonPath("$.items[0].resourceId").value(Long.toString(sender.id())))
                    .andExpect(jsonPath("$.hasNext").value(false));
        } finally {
            jdbc.update("DELETE FROM audit_events WHERE correlation_id = ?", failure);
        }
    }

    @Test
    void loginEventSurvivesAccountDeletion() throws Exception {
        UUID id = requestId(login(PASSWORD).andExpect(status().isOk()));
        jdbc.update("DELETE FROM wallets WHERE id = ?", sender.walletId());
        jdbc.update("DELETE FROM users WHERE id = ?", sender.id());

        assertThat(event(id)).containsEntry("actor_user_id", sender.id())
                .containsEntry("resource_id", Long.toString(sender.id()));
    }

    @Test
    void successfulTransferIsAuditedOnceAcrossRetries() throws Exception {
        UUID success = requestId(transfer(300, "one-request").andExpect(status().isCreated()));
        UUID replay = requestId(transfer(300, "one-request").andExpect(status().isCreated()));
        Map<String, Object> posted = event(success);
        assertThat(posted).containsEntry("event_type", "TRANSFER").containsEntry("outcome", "SUCCESS")
                .containsEntry("actor_user_id", sender.id()).containsEntry("metadata", "{}");
        assertThat(count("SELECT count(*) FROM audit_events WHERE correlation_id = ?", replay)).isZero();
        assertThat(count("SELECT count(*) FROM transfers WHERE reference = ?", posted.get("resource_id"))).isOne();
        assertThat(count("""
                SELECT count(*) FROM ledger_entries l JOIN transfers t ON l.transfer_id = t.id
                WHERE t.reference = ?
                """, posted.get("resource_id"))).isEqualTo(2);
        assertThat(balance(sender)).isEqualTo(700);
        assertThat(balance(recipient)).isEqualTo(300);
    }

    @Test
    void rollingBackPostingAlsoRollsBackItsVisibleAuditRow() {
        String reference = transactions.execute(transaction -> {
            String ref = transfers.transfer(sender.id(),
                    new TransferRequest(recipient.email(), 300L, null, "rollback-key")).transferReference();
            assertThat(count("SELECT count(*) FROM audit_events WHERE resource_id = ? AND outcome = 'SUCCESS'", ref))
                    .isOne();
            transaction.setRollbackOnly();
            return ref;
        });

        assertThat(count("SELECT count(*) FROM audit_events WHERE resource_id = ?", reference)).isZero();
        assertThat(count("SELECT count(*) FROM transfers WHERE reference = ?", reference)).isZero();
        assertThat(count("SELECT count(*) FROM ledger_entries WHERE wallet_id = ?", sender.walletId())).isZero();
        assertThat(balance(sender)).isEqualTo(1000);
        assertThat(balance(recipient)).isZero();
    }

    @Test
    void businessRejectionCommitsAuditAndLeavesBalancesIntact() throws Exception {
        UUID denied = requestId(transfer(1001, "rejected").andExpect(status().isUnprocessableEntity()));
        assertThat(event(denied)).containsEntry("event_type", "TRANSFER").containsEntry("outcome", "DENIED")
                .containsEntry("actor_user_id", sender.id()).containsEntry("resource_id", null)
                .containsEntry("metadata", "{\"reason\": \"INSUFFICIENT_FUNDS\"}");
        assertThat(count("SELECT count(*) FROM transfers WHERE sender_wallet_id = ?", sender.walletId())).isZero();
        assertThat(balance(sender)).isEqualTo(1000);
        assertThat(balance(recipient)).isZero();
    }

    @Test
    void freezeAndUnfreezeAuditOnlyAppliedChangesAndKeepExistingRecords() throws Exception {
        UUID freeze = requestId(walletCommand("freeze").andExpect(status().isOk()));
        UUID repeat = requestId(walletCommand("freeze").andExpect(status().isOk()));
        UUID unfreeze = requestId(walletCommand("unfreeze").andExpect(status().isOk()));

        assertThat(event(freeze)).containsEntry("event_type", "WALLET_FREEZE")
                .containsEntry("resource_id", Long.toString(sender.walletId()))
                .containsEntry("actor_user_id", admin.id()).containsEntry("metadata", "{}");
        assertThat(event(unfreeze)).containsEntry("event_type", "WALLET_UNFREEZE");
        assertThat(count("SELECT count(*) FROM audit_events WHERE correlation_id = ?", repeat)).isZero();
        assertThat(count("SELECT count(*) FROM admin_audit_logs WHERE administrator_user_id = ?", admin.id()))
                .isEqualTo(3);
    }

    @Test
    void auditRetrievalDenialsAreAuditedAndPaginationIsBounded() throws Exception {
        UUID anonymous = requestId(mvc.perform(get(EVENTS).header("Authorization", "Bearer invalid-sensitive-token"))
                .andExpect(status().isUnauthorized()));
        try {
            UUID repeated = requestId(mvc.perform(get(EVENTS)).andExpect(status().isUnauthorized()));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE correlation_id = ?",
                    Long.class, repeated)).isZero();
            assertThat(event(anonymous)).containsEntry("event_type", "ACCESS_DENIED")
                    .containsEntry("outcome", "DENIED").containsEntry("actor_user_id", null)
                    .containsEntry("metadata", "{\"reason\": \"AUTHENTICATION_REQUIRED\"}");
        } finally {
            jdbc.update("DELETE FROM audit_events WHERE correlation_id = ?", anonymous);
        }
        UUID forbidden = requestId(mvc.perform(get(EVENTS).header("Authorization", sender.bearer()))
                .andExpect(status().isForbidden()));
        assertThat(event(forbidden)).containsEntry("event_type", "ACCESS_DENIED")
                .containsEntry("actor_user_id", sender.id()).containsEntry("resource_id", "ADMIN_API");
        mvc.perform(get(EVENTS).header("Authorization", admin.bearer()).param("size", "101"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(EVENTS).header("Authorization", admin.bearer()).param("page", "-1"))
                .andExpect(status().isBadRequest());
    }

    private Account account(String role, String hash, long balance) {
        String email = UUID.randomUUID() + "@audit.finwallet.test";
        long id = jdbc.queryForObject("""
                INSERT INTO users (email, password_hash, full_name, role) VALUES (?, ?, 'Audit Fixture', ?)
                RETURNING id
                """, Long.class, email, hash, role);
        long walletId = jdbc.queryForObject("INSERT INTO wallets (user_id, balance) VALUES (?, ?) RETURNING id",
                Long.class, id, balance);
        return new Account(id, walletId, email, "Bearer " + jwt.generateToken(email, id));
    }

    private ResultActions login(String password) throws Exception {
        return mvc.perform(post("/api/auth/login").header("X-Request-ID", "untrusted-input")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"%s","password":"%s"}
                        """.formatted(sender.email(), password)));
    }

    private ResultActions transfer(long amount, String key) throws Exception {
        return mvc.perform(post("/api/transfers").header("Authorization", sender.bearer())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"recipientEmail":"%s","amount":%d,"description":"private text","idempotencyKey":"%s"}
                        """.formatted(recipient.email(), amount, key)));
    }

    private ResultActions walletCommand(String command) throws Exception {
        return mvc.perform(post("/api/admin/wallets/{id}/{command}", sender.walletId(), command)
                .header("Authorization", admin.bearer()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"internal operator notes\"}"));
    }

    private UUID requestId(ResultActions result) throws Exception {
        return UUID.fromString(result.andExpect(header().exists("X-Request-ID"))
                .andReturn().getResponse().getHeader("X-Request-ID"));
    }

    private Map<String, Object> event(UUID correlationId) {
        return jdbc.queryForMap("""
                SELECT event_type, actor_user_id, resource_id, outcome, metadata::text AS metadata
                FROM audit_events WHERE correlation_id = ?
                """, correlationId);
    }

    private long balance(Account account) {
        return count("SELECT balance FROM wallets WHERE id = ?", account.walletId());
    }

    private long count(String sql, Object argument) {
        return jdbc.queryForObject(sql, Long.class, argument);
    }

    private record Account(long id, long walletId, String email, String bearer) {}
}
