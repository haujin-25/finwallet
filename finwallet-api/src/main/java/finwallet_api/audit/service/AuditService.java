package finwallet_api.audit.service;

import finwallet_api.audit.dto.AuditEvent.Outcome;
import finwallet_api.audit.dto.AuditEvent.Reason;
import finwallet_api.audit.dto.AuditEvent.Resource;
import finwallet_api.audit.dto.AuditEvent.Type;
import finwallet_api.audit.repository.AuditEventRepository;
import finwallet_api.common.security.UserPrincipal;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private static final long DENIAL_INTERVAL = TimeUnit.MINUTES.toNanos(1);
    private final long[] nextDenial = new long[4];

    private final AuditEventRepository repository;
    private final TransactionTemplate independent;

    public AuditService(AuditEventRepository repository, PlatformTransactionManager transactions) {
        Arrays.fill(nextDenial, Long.MIN_VALUE);
        this.repository = repository;
        this.independent = new TransactionTemplate(transactions);
        independent.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void loginSucceeded(long actorId) {
        repository.append(Type.LOGIN, actorId, Resource.ACCOUNT, Long.toString(actorId),
                Outcome.SUCCESS, AuditCorrelationFilter.currentId(), null);
    }

    public void loginFailed(Reason reason) {
        recordIndependently(Type.LOGIN, null, Resource.ACCOUNT, null,
                Outcome.FAILURE, AuditCorrelationFilter.currentId(), reason);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void refreshSucceeded(long actorId, UUID sessionId) {
        repository.append(Type.REFRESH, actorId, Resource.SESSION, sessionId.toString(),
                Outcome.SUCCESS, AuditCorrelationFilter.currentId(), null);
    }

    public void refreshFailed() {
        recordIndependently(Type.REFRESH, null, Resource.SESSION, null,
                Outcome.FAILURE, AuditCorrelationFilter.currentId(), Reason.INVALID_REFRESH);
    }

    public void refreshReuseDetected(UUID sessionId) {
        recordIndependently(Type.REFRESH_REUSE, null, Resource.SESSION, sessionId.toString(),
                Outcome.DENIED, AuditCorrelationFilter.currentId(), Reason.TOKEN_REUSE);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void loggedOut(long actorId, UUID sessionId) {
        repository.append(Type.LOGOUT, actorId, Resource.SESSION, sessionId.toString(),
                Outcome.SUCCESS, AuditCorrelationFilter.currentId(), null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void transferSucceeded(long actorId, String transferReference) {
        repository.append(Type.TRANSFER, actorId, Resource.TRANSFER, transferReference,
                Outcome.SUCCESS, AuditCorrelationFilter.currentId(), null);
    }

    public void transferRejected(long actorId, Reason reason) {
        recordIndependently(Type.TRANSFER, actorId, Resource.TRANSFER, null,
                Outcome.DENIED, AuditCorrelationFilter.currentId(), reason);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void walletStatusChanged(long actorId, long walletId, boolean frozen) {
        repository.append(frozen ? Type.WALLET_FREEZE : Type.WALLET_UNFREEZE, actorId, Resource.WALLET,
                Long.toString(walletId), Outcome.SUCCESS, AuditCorrelationFilter.currentId(), null);
    }

    public void passwordResetRequested() {
        recordIndependently(Type.PASSWORD_RESET_REQUESTED, null, Resource.API, "AUTH_API",
                Outcome.SUCCESS, AuditCorrelationFilter.currentId(), null);
    }

    public void passwordResetRejected() {
        recordIndependently(Type.PASSWORD_RESET_REJECTED, null, Resource.API, "AUTH_API",
                Outcome.DENIED, AuditCorrelationFilter.currentId(), Reason.INVALID_RESET_TOKEN);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void passwordResetCompleted(long userId) {
        UUID correlation = AuditCorrelationFilter.currentId();
        String resourceId = Long.toString(userId);
        repository.append(Type.PASSWORD_RESET_COMPLETED, userId, Resource.ACCOUNT, resourceId,
                Outcome.SUCCESS, correlation, null);
        repository.append(Type.RESET_SESSIONS_REVOKED, userId, Resource.ACCOUNT, resourceId,
                Outcome.SUCCESS, correlation, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void withdrawalDispatched(String reference) {
        withdrawal(Type.WITHDRAWAL_DISPATCHED, null, reference, Outcome.SUCCESS, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void withdrawalCancelled(String reference, Long actorId) {
        withdrawal(Type.WITHDRAWAL_CANCELLED, actorId, reference, Outcome.SUCCESS,
                actorId == null ? Reason.RESERVATION_EXPIRED : Reason.CUSTOMER_CANCELLED);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void withdrawalRequiresReview(String reference) {
        withdrawal(Type.WITHDRAWAL_REVIEW, null, reference, Outcome.FAILURE, Reason.PROVIDER_TIMEOUT);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void withdrawalSettled(String reference, boolean completed) {
        withdrawal(Type.WITHDRAWAL_SETTLED, null, reference, completed ? Outcome.SUCCESS : Outcome.FAILURE, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void refundRequested(String reference, long actorId) {
        withdrawal(Type.REFUND_REQUESTED, actorId, reference, Outcome.SUCCESS, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void refundSettled(String reference, boolean completed) {
        withdrawal(Type.REFUND_SETTLED, null, reference, completed ? Outcome.SUCCESS : Outcome.FAILURE, null);
    }

    private void withdrawal(Type type, Long actorId, String reference, Outcome outcome, Reason reason) {
        repository.append(type, actorId, Resource.FUNDING, reference, outcome,
                AuditCorrelationFilter.currentId(), reason);
    }

    public void rateLimited(HttpServletRequest request, Reason category) {
        recordIndependently(Type.ACCESS_DENIED, null, Resource.API, "AUTH_API", Outcome.DENIED,
                AuditCorrelationFilter.correlationId(request), category);
    }

    public void accessDenied(HttpServletRequest request, boolean authenticationRequired) {
        if (request.getDispatcherType() == DispatcherType.ERROR) {
            return;
        }
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        Long actorId = authentication != null && authentication.getPrincipal() instanceof UserPrincipal principal
                ? principal.id() : null;
        String adminPath = request.getContextPath() + "/api/admin";
        String path = request.getRequestURI();
        boolean admin = path.equals(adminPath) || path.startsWith(adminPath + "/");
        if (!sampleDenial(admin, authenticationRequired)) {
            return;
        }
        recordIndependently(Type.ACCESS_DENIED, actorId, Resource.API, admin ? "ADMIN_API" : "PROTECTED_API", Outcome.DENIED,
                AuditCorrelationFilter.correlationId(request),
                authenticationRequired ? Reason.AUTHENTICATION_REQUIRED : Reason.INSUFFICIENT_AUTHORITY);
    }

    private synchronized boolean sampleDenial(boolean admin, boolean authenticationRequired) {
        int bucket = (admin ? 2 : 0) + (authenticationRequired ? 1 : 0);
        long now = System.nanoTime();
        if (now < nextDenial[bucket]) {
            return false;
        }
        nextDenial[bucket] = now + DENIAL_INTERVAL;
        return true;
    }

    private void recordIndependently(Type type, Long actorId, Resource resource, String resourceId,
                                     Outcome outcome, UUID correlationId, Reason reason) {
        try {
            independent.executeWithoutResult(status ->
                    repository.append(type, actorId, resource, resourceId, outcome, correlationId, reason));
        } catch (RuntimeException failure) {
            // The original denial still stands. Database exception text can contain SQL parameters.
            log.error("Independent audit write failed for {} (correlation {}, error {})",
                    type, correlationId, failure.getClass().getSimpleName());
        }
    }
}
