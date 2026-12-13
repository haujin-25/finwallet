package finwallet_api.database;

import com.jayway.jsonpath.JsonPath;
import jakarta.persistence.EntityManager;
import java.sql.SQLException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "FINWALLET_TEST_RUNTIME_ROLE", matches = "[a-z_][a-z_0-9]{0,62}")
class RuntimePrivilegesIntegrationTest {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;
    @Autowired private MockMvc mvc;
    @Autowired private EntityManager entityManager;

    @Test
    void runtimeCanRegisterAuthenticatePostTransferAndReadHistory() {
        transactions.executeWithoutResult(transaction -> {
            transaction.setRollbackOnly();
            useRuntimeRole();
            jdbc.update("""
                    UPDATE funding_operations SET withdrawal_state = withdrawal_state,
                        next_action_at = next_action_at, dispatched_at = dispatched_at,
                        review_required_at = review_required_at, gateway_attempts = gateway_attempts,
                        gateway_next_attempt_at = gateway_next_attempt_at, gateway_acknowledged_at = gateway_acknowledged_at
                    WHERE false
                    """);
            try {
                register("runtime-sender@finwallet.test");
                register("runtime-recipient@finwallet.test");
                jdbc.update("""
                        UPDATE wallets SET balance = 100 WHERE user_id =
                            (SELECT id FROM users WHERE email = 'runtime-sender@finwallet.test')
                        """);
                entityManager.clear();
                var login = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("""
                        {"email":"runtime-sender@finwallet.test","password":"Runtime-Test-Password"}
                        """)).andExpect(status().isOk()).andReturn();
                String token = JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");
                mvc.perform(post("/api/transfers").header("Authorization", "Bearer " + token)
                                .contentType(MediaType.APPLICATION_JSON).content("""
                                {"recipientEmail":"runtime-recipient@finwallet.test",
                                 "amount":20,"idempotencyKey":"runtime-role-transfer"}
                                """)).andExpect(status().isCreated());
                assertThat(jdbc.queryForObject("""
                        SELECT count(*) FROM ledger_entries e JOIN transfers t ON t.id = e.transfer_id
                        WHERE t.idempotency_key = 'runtime-role-transfer'
                        """, Long.class)).isEqualTo(2);
                mvc.perform(get("/api/wallets/me/activity").header("Authorization", "Bearer " + token))
                        .andExpect(status().isOk());
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
        });
    }

    @Test
    void runtimeCannotRewriteAppendOnlyHistoryOrAssignAdministrativeRoles() {
        var protectedColumns = Map.of("transfers", "amount", "ledger_entries", "amount",
                "funding_ledger_entries", "amount", "audit_events", "occurred_at",
                "admin_audit_logs", "occurred_at", "transfer_risk_alerts", "occurred_at",
                "funding_provider_events", "occurred_at");
        protectedColumns.forEach((relation, column) -> {
            denied("UPDATE " + relation + " SET " + column + " = " + column + " WHERE false");
            denied("DELETE FROM " + relation + " WHERE false");
            denied("TRUNCATE " + relation);
        });
        denied("UPDATE users SET role = 'ROLE_ADMIN' WHERE false");
        denied("INSERT INTO users (role) SELECT 'ROLE_ADMIN' WHERE false");
        denied("DELETE FROM flyway_schema_history WHERE false");
        denied("CREATE TABLE public.unexpected_runtime_table (id bigint)");
        denied("ALTER TABLE wallets ADD COLUMN unexpected_runtime_column bigint");
    }

    private void register(String email) throws Exception {
        mvc.perform(post("/api/users/register").contentType(MediaType.APPLICATION_JSON).content("""
                {"email":"%s","fullName":"Runtime Fixture","password":"Runtime-Test-Password"}
                """.formatted(email))).andExpect(status().isCreated());
    }

    private void denied(String statement) {
        assertThatThrownBy(() -> transactions.executeWithoutResult(transaction -> {
            transaction.setRollbackOnly();
            useRuntimeRole();
            jdbc.execute(statement);
        })).isInstanceOfSatisfying(DataAccessException.class, failure ->
                assertThat(failure.getMostSpecificCause()).isInstanceOfSatisfying(SQLException.class,
                        sql -> assertThat(sql.getSQLState()).isEqualTo("42501")));
    }

    private void useRuntimeRole() {
        String role = System.getenv("FINWALLET_TEST_RUNTIME_ROLE");
        jdbc.execute("SET LOCAL ROLE " + jdbc.queryForObject("SELECT quote_ident(?)", String.class, role));
    }
}
