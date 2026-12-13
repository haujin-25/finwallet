package finwallet_api.database;

import java.util.UUID;
import java.util.function.Consumer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class MigrationUpgradeIntegrationTest {
    @Autowired private JdbcTemplate jdbc;
    @Value("${spring.datasource.url}") private String database;
    @Value("${spring.datasource.username}") private String username;
    @Value("${spring.datasource.password:}") private String password;

    @Test
    void upgradesBackendFundingInstructionFromVersion17() {
        inSchema("classpath:db/migration", "17", fixture -> {
            fixture.jdbc().update("""
                    INSERT INTO users (email, password_hash, full_name)
                    VALUES ('upgrade@finwallet.test', 'unused', 'Upgrade Fixture')
                    """);
            fixture.jdbc().update("INSERT INTO wallets (user_id) SELECT id FROM users");
            fixture.jdbc().update("""
                    INSERT INTO funding_operations (reference, wallet_id, operation_type, status, amount,
                                                    currency, idempotency_key, provider_reference, created_at)
                    SELECT 'upgrade-funding', id, 'DEPOSIT', 'PENDING', 100, 'MYR', 'upgrade-key',
                           'upgrade-provider', clock_timestamp()
                    FROM wallets
                    """);

            fixture.upgrade();

            assertThat(fixture.jdbc().queryForList("""
                    SELECT amount, status, idempotency_key, original_funding_id FROM funding_operations
                    WHERE reference = 'upgrade-funding'
                    """)).singleElement().satisfies(row -> {
                assertThat(row.get("amount")).isEqualTo(100L);
                assertThat(row.get("status")).isEqualTo("PENDING");
                assertThat(row.get("idempotency_key")).isEqualTo("upgrade-key");
                assertThat(row.get("original_funding_id")).isNull();
            });
        });
    }

    @Test
    void upgradesGatewayOutboxFromVersion1() {
        inSchema("classpath:gateway/db/migration", "1", fixture -> {
            fixture.jdbc().update("""
                    INSERT INTO gateway_payments (transaction_reference, instruction_reference, merchant_account,
                        idempotency_key, amount, currency, direction)
                    VALUES ('upgrade-payment', 'upgrade-instruction', 'upgrade-merchant', 'upgrade-key',
                            100, 'MYR', 'DEPOSIT')
                    """);
            fixture.jdbc().update("""
                    INSERT INTO gateway_webhook_outbox (transaction_reference, event_id, payload, canonical,
                                                        available_at, next_attempt_at, attempts)
                    VALUES ('upgrade-payment', ?,
                            convert_to('{"outcome":"SUCCESS"}', 'UTF8'), true,
                            clock_timestamp(), clock_timestamp(), 2)
                    """, UUID.randomUUID());

            fixture.upgrade();

            assertThat(fixture.jdbc().queryForList("""
                    SELECT outcome, attempts, delivered_at FROM gateway_webhook_outbox
                    WHERE transaction_reference = 'upgrade-payment'
                    """)).singleElement().satisfies(row -> {
                assertThat(row.get("outcome")).isEqualTo("SUCCESS");
                assertThat(row.get("attempts")).isEqualTo(2);
                assertThat(row.get("delivered_at")).isNull();
            });
        });
    }

    private void inSchema(String locations, String target, Consumer<UpgradeFixture> exercise) {
        String schema = "upgrade_test_" + UUID.randomUUID().toString().replace("-", "");
        String scopedUrl = database + (database.contains("?") ? "&" : "?") + "currentSchema=" + schema;
        var source = new DriverManagerDataSource(scopedUrl, username, password);
        try {
            Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema)
                    .locations(locations).target(target).load().migrate();
            Flyway latest = Flyway.configure().dataSource(source).schemas(schema).defaultSchema(schema)
                    .locations(locations).load();
            exercise.accept(new UpgradeFixture(new JdbcTemplate(source), latest));
        } finally {
            jdbc.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
        }
    }

    private record UpgradeFixture(JdbcTemplate jdbc, Flyway latest) {
        void upgrade() {
            assertThat(latest.migrate().migrationsExecuted).isPositive();
            latest.validate();
            assertThat(latest.migrate().migrationsExecuted).isZero();
        }
    }
}
