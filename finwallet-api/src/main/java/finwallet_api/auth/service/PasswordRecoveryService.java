package finwallet_api.auth.service;

import finwallet_api.audit.service.AuditService;
import finwallet_api.auth.mail.PasswordResetMailSender;
import finwallet_api.auth.repository.PasswordResetRepository;
import finwallet_api.auth.repository.RefreshSessionRepository;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PasswordRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(PasswordRecoveryService.class);

    private final PasswordResetRepository resets;
    private final RefreshSessionRepository sessions;
    private final PasswordEncoder passwords;
    private final PasswordResetMailSender mail;
    private final PasswordResetLink links;
    private final AuditService audit;
    private final Executor executor;
    private final TransactionTemplate transactions;

    PasswordRecoveryService(PasswordResetRepository resets, RefreshSessionRepository sessions,
                            PasswordEncoder passwords, PasswordResetMailSender mail, PasswordResetLink links,
                            AuditService audit, @Qualifier("passwordRecoveryExecutor") Executor executor,
                            PlatformTransactionManager manager) {
        this.resets = resets;
        this.sessions = sessions;
        this.passwords = passwords;
        this.mail = mail;
        this.links = links;
        this.audit = audit;
        this.executor = executor;
        this.transactions = new TransactionTemplate(manager);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public void request(String normalizedEmail) {
        try {
            executor.execute(() -> deliver(normalizedEmail));
        } catch (RejectedExecutionException busy) {
            log.warn("Password recovery queue is full or unavailable");
        }
    }

    public boolean reset(String token, String newPassword) {
        byte[] hash = OpaqueToken.hashIfValid(token);
        if (hash == null) {
            return false;
        }
        Long userId = resets.findEligibleAccount(hash).orElse(null);
        if (userId == null) {
            return false;
        }

        String passwordHash = passwords.encode(newPassword);
        return Boolean.TRUE.equals(transactions.execute(status -> {
            // All reset writers lock the user first. Recheck the token after waiting for that lock.
            if (!resets.lockActiveAccount(userId) || !resets.consume(userId, hash)) {
                return false;
            }
            resets.updatePassword(userId, passwordHash);
            resets.invalidateOutstanding(userId);
            sessions.revokeAll(userId);
            audit.passwordResetCompleted(userId);
            return true;
        }));
    }

    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1M")
    void purgeExpired() {
        resets.purgeExpiredBatch();
    }

    private void deliver(String normalizedEmail) {
        try {
            String token = OpaqueToken.generate();
            boolean issued = Boolean.TRUE.equals(transactions.execute(status ->
                    resets.lockActiveAccount(normalizedEmail).map(userId -> {
                        resets.create(userId, OpaqueToken.hashIfValid(token));
                        return true;
                    }).orElse(false)));
            if (issued) {
                mail.send(normalizedEmail, links.withToken(token));
            }
        } catch (RuntimeException failure) {
            // SMTP exceptions can include the complete message.
            log.warn("Password recovery delivery failed ({})", failure.getClass().getSimpleName());
        }
    }
}
