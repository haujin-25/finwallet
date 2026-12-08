package finwallet_api.common.security;

import javax.sql.DataSource;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component("finwalletDependencies")
class FinwalletDependenciesHealth implements HealthIndicator {
    private final JdbcTemplate jdbc;
    private final RedisConnectionFactory redis;

    FinwalletDependenciesHealth(DataSource database, RedisConnectionFactory redis) {
        jdbc = new JdbcTemplate(database);
        jdbc.setQueryTimeout(2);
        this.redis = redis;
    }

    @Override
    public Health health() {
        try (var connection = redis.getConnection()) {
            jdbc.queryForList("SELECT 1 FROM wallets LIMIT 0");
            if ("PONG".equals(connection.ping())) return Health.up().build();
        } catch (DataAccessException unavailable) {
            // A readiness probe discloses status only.
        }
        return Health.down().build();
    }
}
