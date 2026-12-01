package finwallet_api.auth.service;

import finwallet_api.audit.service.AuditService;
import finwallet_api.auth.dto.LoginResponse;
import finwallet_api.auth.repository.RefreshSessionRepository;
import finwallet_api.auth.repository.RefreshSessionRepository.Session;
import finwallet_api.common.security.JwtService;
import finwallet_api.user.repository.UserRepository;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RefreshSessionService {

    private final RefreshSessionRepository sessions;
    private final UserRepository users;
    private final JwtService jwt;
    private final AuditService audit;
    private final long lifetimeSeconds;

    public RefreshSessionService(RefreshSessionRepository sessions, UserRepository users, JwtService jwt,
                                 AuditService audit, @Value("${finwallet.auth.refresh-lifetime-seconds}") long lifetimeSeconds) {
        if (lifetimeSeconds < 1 || lifetimeSeconds > 604800) {
            throw new IllegalArgumentException("Refresh lifetime must be between 1 and 604800 seconds");
        }
        this.sessions = sessions;
        this.users = users;
        this.jwt = jwt;
        this.audit = audit;
        this.lifetimeSeconds = lifetimeSeconds;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Credentials open(long userId, String email, long credentialVersion) {
        OffsetDateTime now = sessions.now();
        OffsetDateTime expiresAt = now.plusSeconds(lifetimeSeconds);
        UUID sessionId = UUID.randomUUID();
        String token = OpaqueToken.generate();
        sessions.open(sessionId, userId, now, expiresAt);
        sessions.insertToken(sessionId, OpaqueToken.hashIfValid(token), now);
        return credentials(userId, email, credentialVersion, token, expiresAt);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, propagation = Propagation.REQUIRES_NEW)
    public RefreshResult refresh(String token) {
        byte[] hash = OpaqueToken.hashIfValid(token);
        Session session = lock(hash);
        if (session == null) {
            return new RefreshResult.Rejected();
        }
        OffsetDateTime now = sessions.now();
        if (!session.activeAt(now)) {
            return new RefreshResult.Rejected();
        }
        if (sessions.consumed(hash)) {
            sessions.revoke(session.id(), now);
            // Return normally so revocation commits before the controller returns a generic 401.
            return new RefreshResult.Reused(session.id());
        }
        var user = users.findById(session.userId()).orElse(null);
        if (user == null || !"ACTIVE".equals(user.getStatus())) {
            return new RefreshResult.Rejected();
        }

        String replacement = OpaqueToken.generate();
        sessions.rotate(session.id(), hash, OpaqueToken.hashIfValid(replacement), now);
        audit.refreshSucceeded(session.userId(), session.id());
        return new RefreshResult.Rotated(credentials(user.getId(), user.getEmail(), user.getCredentialVersion(),
                replacement, session.expiresAt()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void logout(String token) {
        Session session = lock(OpaqueToken.hashIfValid(token));
        if (session == null) {
            return;
        }
        OffsetDateTime now = sessions.now();
        if (session.activeAt(now)) {
            sessions.revoke(session.id(), now);
            audit.loggedOut(session.userId(), session.id());
        }
    }

    private Session lock(byte[] hash) {
        return hash == null ? null : sessions.lockForToken(hash).orElse(null);
    }

    private Credentials credentials(long userId, String email, long credentialVersion,
                                    String token, OffsetDateTime expiresAt) {
        return new Credentials(new LoginResponse(jwt.generateVersionedToken(email, userId, credentialVersion),
                jwt.getExpirationSeconds()),
                token, expiresAt);
    }

    public record Credentials(LoginResponse response, String refreshToken, OffsetDateTime expiresAt) {
        @Override
        public String toString() {
            return "Credentials[redacted]";
        }
    }

    public sealed interface RefreshResult {
        record Rotated(Credentials credentials) implements RefreshResult {}
        record Rejected() implements RefreshResult {}
        record Reused(UUID sessionId) implements RefreshResult {}
    }
}
