package finwallet_api.auth.repository;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RefreshSessionRepository {

    private final JdbcTemplate jdbc;

    public RefreshSessionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public OffsetDateTime now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
    }

    public void open(UUID sessionId, long userId, OffsetDateTime now, OffsetDateTime expiresAt) {
        jdbc.update("INSERT INTO refresh_sessions (id, user_id, issued_at, expires_at) VALUES (?, ?, ?, ?)",
                sessionId, userId, now, expiresAt);
    }

    public void insertToken(UUID sessionId, byte[] hash, OffsetDateTime now) {
        jdbc.update("INSERT INTO refresh_tokens (token_hash, session_id, issued_at) VALUES (?, ?, ?)",
                hash, sessionId, now);
    }

    public Optional<Session> lockForToken(byte[] hash) {
        return jdbc.query("""
                SELECT s.id, s.user_id, s.expires_at, s.revoked_at
                FROM refresh_tokens t JOIN refresh_sessions s ON s.id = t.session_id
                WHERE t.token_hash = ? FOR UPDATE OF s
                """, (row, index) -> new Session(row.getObject("id", UUID.class), row.getLong("user_id"),
                row.getObject("expires_at", OffsetDateTime.class), row.getObject("revoked_at", OffsetDateTime.class)),
                hash).stream().findFirst();
    }

    public boolean consumed(byte[] hash) {
        // A separate statement at READ COMMITTED observes a rotation that committed while the lock was pending.
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT consumed_at IS NOT NULL FROM refresh_tokens WHERE token_hash = ?", Boolean.class, hash));
    }

    public void rotate(UUID sessionId, byte[] oldHash, byte[] newHash, OffsetDateTime now) {
        jdbc.update("UPDATE refresh_tokens SET consumed_at = ? WHERE token_hash = ?", now, oldHash);
        insertToken(sessionId, newHash, now);
        jdbc.update("UPDATE refresh_sessions SET last_rotated_at = ? WHERE id = ?", now, sessionId);
    }

    public void revoke(UUID sessionId, OffsetDateTime now) {
        jdbc.update("UPDATE refresh_sessions SET revoked_at = ? WHERE id = ?", now, sessionId);
    }

    public void revokeAll(long userId) {
        jdbc.update("""
                UPDATE refresh_sessions SET revoked_at = clock_timestamp()
                WHERE user_id = ? AND revoked_at IS NULL
                """, userId);
    }

    public int purgeExpiredBatch() {
        return jdbc.update("""
                WITH expired AS (
                    SELECT id FROM refresh_sessions
                    WHERE expires_at < clock_timestamp() - INTERVAL '7 days'
                    ORDER BY expires_at, id LIMIT 1000 FOR UPDATE SKIP LOCKED
                )
                DELETE FROM refresh_sessions WHERE id IN (SELECT id FROM expired)
                """);
    }

    public record Session(UUID id, long userId, OffsetDateTime expiresAt, OffsetDateTime revokedAt) {
        public boolean activeAt(OffsetDateTime now) {
            return revokedAt == null && expiresAt.isAfter(now);
        }
    }
}
