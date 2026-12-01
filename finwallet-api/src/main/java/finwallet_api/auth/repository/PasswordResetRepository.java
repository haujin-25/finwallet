package finwallet_api.auth.repository;

import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PasswordResetRepository {

    private final JdbcTemplate jdbc;

    public PasswordResetRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Long> lockActiveAccount(String email) {
        return jdbc.queryForList("SELECT id FROM users WHERE email = ? AND status = 'ACTIVE' FOR UPDATE",
                Long.class, email).stream().findFirst();
    }

    public boolean lockActiveAccount(long userId) {
        return !jdbc.queryForList("SELECT id FROM users WHERE id = ? AND status = 'ACTIVE' FOR UPDATE",
                Long.class, userId).isEmpty();
    }

    public void create(long userId, byte[] hash) {
        jdbc.update("""
                INSERT INTO password_reset_tokens (token_hash, user_id, created_at, expires_at)
                SELECT ?, ?, issued, issued + INTERVAL '15 minutes' FROM (SELECT clock_timestamp() AS issued) t
                """, hash, userId);
    }

    public Optional<Long> findEligibleAccount(byte[] hash) {
        return jdbc.queryForList("""
                SELECT t.user_id FROM password_reset_tokens t JOIN users u ON u.id = t.user_id
                WHERE t.token_hash = ? AND t.consumed_at IS NULL AND t.expires_at > clock_timestamp()
                    AND u.status = 'ACTIVE'
                """, Long.class, hash).stream().findFirst();
    }

    public boolean consume(long userId, byte[] hash) {
        return jdbc.update("""
                UPDATE password_reset_tokens SET consumed_at = clock_timestamp()
                WHERE token_hash = ? AND user_id = ? AND consumed_at IS NULL AND expires_at > clock_timestamp()
                """, hash, userId) == 1;
    }

    public void invalidateOutstanding(long userId) {
        jdbc.update("""
                UPDATE password_reset_tokens SET consumed_at = clock_timestamp()
                WHERE user_id = ? AND consumed_at IS NULL
                """, userId);
    }

    public void updatePassword(long userId, String passwordHash) {
        jdbc.update("""
                UPDATE users SET password_hash = ?, updated_at = clock_timestamp(),
                    credential_version = credential_version + 1
                WHERE id = ?
                """,
                passwordHash, userId);
    }

    public void purgeExpiredBatch() {
        jdbc.update("""
                WITH expired AS (
                    SELECT token_hash FROM password_reset_tokens
                    WHERE expires_at < clock_timestamp() - INTERVAL '24 hours'
                    ORDER BY expires_at, token_hash LIMIT 1000 FOR UPDATE SKIP LOCKED
                )
                DELETE FROM password_reset_tokens WHERE token_hash IN (SELECT token_hash FROM expired)
                """);
    }
}
