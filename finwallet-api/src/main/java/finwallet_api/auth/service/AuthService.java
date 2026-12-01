package finwallet_api.auth.service;

import finwallet_api.audit.service.AuditService;
import finwallet_api.auth.dto.LoginRequest;
import finwallet_api.auth.service.RefreshSessionService.Credentials;
import finwallet_api.common.exception.AccountClosedException;
import finwallet_api.common.exception.AccountSuspendedException;
import finwallet_api.common.exception.InvalidCredentialsException;
import finwallet_api.user.entity.User;
import finwallet_api.user.repository.UserRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    // BCrypt with the same cost as the configured password encoder for unknown accounts.
    private static final String DUMMY_HASH = "$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy";
    private static final String GENERIC_INVALID_CREDENTIALS = "Invalid email or password";
    private static final String SUSPENDED_STATUS = "SUSPENDED";
    private static final String CLOSED_STATUS = "CLOSED";
    private static final String ACTIVE_STATUS = "ACTIVE";

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final RefreshSessionService sessions;
    private final AuditService audit;

    public AuthService(
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            RefreshSessionService sessions,
            AuditService audit
    ) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.sessions = sessions;
        this.audit = audit;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Credentials login(LoginRequest request) {
        User user = userRepository.findByEmail(request.normalizedEmail()).orElse(null);
        boolean passwordMatches = passwordEncoder.matches(request.password(), user == null ? DUMMY_HASH : user.getPasswordHash());

        if (user == null || !passwordMatches) {
            throw new InvalidCredentialsException(GENERIC_INVALID_CREDENTIALS);
        }

        if (SUSPENDED_STATUS.equalsIgnoreCase(user.getStatus())) {
            throw new AccountSuspendedException("Account is suspended");
        }

        if (CLOSED_STATUS.equalsIgnoreCase(user.getStatus())) {
            throw new AccountClosedException("Account is closed");
        }

        // A reset may have committed after the password was checked. Hold the user lock through issuance.
        if (!ACTIVE_STATUS.equalsIgnoreCase(user.getStatus())
                || userRepository.lockCurrentCredentials(user.getId(), user.getPasswordHash()).isEmpty()) {
            throw new InvalidCredentialsException(GENERIC_INVALID_CREDENTIALS);
        }

        Credentials credentials = sessions.open(user.getId(), user.getEmail(), user.getCredentialVersion());
        audit.loginSucceeded(user.getId());
        return credentials;
    }
}
