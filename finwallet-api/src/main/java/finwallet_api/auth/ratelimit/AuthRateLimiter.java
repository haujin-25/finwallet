package finwallet_api.auth.ratelimit;

import finwallet_api.audit.dto.AuditEvent.Reason;
import finwallet_api.audit.service.AuditService;
import finwallet_api.auth.ratelimit.RateLimitProperties.Window;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

@Service
public class AuthRateLimiter {

    private static final Logger log = LoggerFactory.getLogger(AuthRateLimiter.class);
    private static final long PROBE_INTERVAL = TimeUnit.SECONDS.toNanos(2);
    private static final Window AUDIT_WINDOW = new Window(1, 60);

    private final RateLimitProperties policies;
    private final RedisRateLimitStore redis;
    private final LocalRateLimitStore emergency = new LocalRateLimitStore(4096);
    private final LocalRateLimitStore emergencyAudit = new LocalRateLimitStore(16);
    private final AtomicLong redisRetryAt = new AtomicLong();
    private final ClientAddress addresses;
    private final AuditService audit;
    private final SecretKeySpec secret;
    private final String prefix;

    AuthRateLimiter(RateLimitProperties policies, RedisRateLimitStore redis, ClientAddress addresses, AuditService audit) {
        this.policies = policies;
        this.redis = redis;
        this.addresses = addresses;
        this.audit = audit;
        this.secret = new SecretKeySpec(policies.keySecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        this.prefix = "finwallet:" + policies.namespace() + ":auth:rl:v1:";
    }

    public long checkIp(HttpServletRequest request, boolean refresh) {
        return check(request, key(refresh ? "refresh-ip" : "login-ip", addresses.resolve(request)),
                refresh ? policies.refreshIp() : policies.loginIp(),
                refresh ? Reason.RATE_REFRESH_IP : Reason.RATE_LOGIN_IP);
    }

    public boolean allowForgotPassword(HttpServletRequest request, String normalizedEmail) {
        return check(request, key("forgot-ip", addresses.resolve(request)), policies.forgotIp(), Reason.RATE_FORGOT_IP) == 0
                && check(request, key("forgot-account", normalizedEmail), policies.forgotAccount(),
                         Reason.RATE_FORGOT_ACCOUNT) == 0;
    }

    public long checkResetIp(HttpServletRequest request) {
        return check(request, key("reset-ip", addresses.resolve(request)), policies.resetIp(), Reason.RATE_RESET_IP);
    }

    public long checkRegistrationIp(HttpServletRequest request) {
        return check(request, key("registration-ip", addresses.resolve(request)), policies.registrationIp(),
                Reason.RATE_REGISTRATION_IP);
    }

    private long check(HttpServletRequest request, String key, Window window, Reason category) {
        long wait = hit(key, window);
        if (wait > 0) {
            auditDenial(request, category);
        }
        return wait;
    }

    public LoginAttempt checkAccount(HttpServletRequest request, String normalizedEmail) {
        String pairKey = key("login-pair", addresses.resolve(request) + "\n" + normalizedEmail);
        long wait = hit(pairKey, policies.loginPair());
        if (wait > 0) {
            auditDenial(request, Reason.RATE_LOGIN_PAIR);
            return new LoginAttempt(null, null, false, wait);
        }

        // Both account keys share the same Redis Cluster hash tag.
        String accountKey = prefix + "account:{" + digest("account", normalizedEmail) + "}";
        String attempt = UUID.randomUUID().toString();
        Window window = policies.loginFailures();
        Long distributed = distributed(() -> redis.reserve(accountKey, attempt, window));
        if (distributed == null) {
            wait = emergency.reserve(accountKey, attempt, window.emergency());
        } else {
            wait = distributed;
        }
        if (wait > 0) {
            auditDenial(request, Reason.RATE_LOGIN_ACCOUNT);
        }
        return new LoginAttempt(accountKey, attempt, distributed != null, wait);
    }

    public void finish(LoginAttempt attempt, boolean failed) {
        Window window = policies.loginFailures();
        int throttle = policies.accountThrottleSeconds();
        if (attempt.distributed()) {
            distributed(() -> {
                redis.finish(attempt.key(), attempt.id(), window, throttle, failed);
                return 0;
            });
        } else {
            emergency.finish(attempt.key(), attempt.id(), window.emergency(), throttle, failed);
        }
    }

    private long hit(String key, Window window) {
        Long result = distributed(() -> redis.hit(key, window));
        return result != null ? result : emergency.hit(key, window.emergency());
    }

    private void auditDenial(HttpServletRequest request, Reason category) {
        String key = prefix + "audit:" + category.name();
        Long wait = distributed(() -> redis.hit(key, AUDIT_WINDOW));
        if ((wait != null ? wait : emergencyAudit.hit(key, AUDIT_WINDOW)) == 0) {
            audit.rateLimited(request, category);
        }
    }

    private Long distributed(LongSupplier operation) {
        long deadline = redisRetryAt.get();
        long probe = 0;
        if (deadline != 0) {
            long now = System.nanoTime();
            if (now - deadline < 0 || !redisRetryAt.compareAndSet(deadline, now + PROBE_INTERVAL)) {
                return null;
            }
            probe = now + PROBE_INTERVAL;
        }
        try {
            long result = operation.getAsLong();
            if (probe != 0 && redisRetryAt.compareAndSet(probe, 0)) {
                log.info("Redis authentication rate limiting recovered");
            }
            return result;
        } catch (DataAccessException failure) {
            if (redisRetryAt.getAndSet(System.nanoTime() + PROBE_INTERVAL) == 0) {
                log.warn("Redis authentication rate limiting unavailable, using local limits");
            }
            return null;
        }
    }

    private String key(String category, String value) {
        return prefix + category + ":" + digest(category, value);
    }

    private String digest(String category, String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(secret);
            mac.update(category.getBytes(StandardCharsets.UTF_8));
            mac.update((byte) 0);
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("HMAC-SHA256 is unavailable", failure);
        }
    }

    public record LoginAttempt(String key, String id, boolean distributed, long retryMillis) {}
}
