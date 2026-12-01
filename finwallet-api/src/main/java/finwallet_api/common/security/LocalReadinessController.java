package finwallet_api.common.security;

import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@ConditionalOnProperty(name = "finwallet.local-readiness-enabled", havingValue = "true")
class LocalReadinessController {

    private final JdbcTemplate jdbc;
    private final RedisConnectionFactory redis;

    LocalReadinessController(DataSource database, RedisConnectionFactory redis) {
        jdbc = new JdbcTemplate(database);
        jdbc.setQueryTimeout(2);
        this.redis = redis;
    }

    @GetMapping("/health/ready")
    ResponseEntity<Void> readiness() {
        try (var connection = redis.getConnection()) {
            jdbc.queryForList("SELECT 1 FROM wallets LIMIT 0");
            if ("PONG".equals(connection.ping())) {
                return ResponseEntity.ok().build();
            }
        } catch (DataAccessException unavailable) {
            return ResponseEntity.status(503).build();
        }
        return ResponseEntity.status(503).build();
    }
}
