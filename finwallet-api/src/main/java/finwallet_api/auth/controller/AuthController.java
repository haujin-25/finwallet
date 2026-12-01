package finwallet_api.auth.controller;

import finwallet_api.audit.dto.AuditEvent.Reason;
import finwallet_api.audit.service.AuditService;
import finwallet_api.auth.dto.LoginRequest;
import finwallet_api.auth.dto.LoginResponse;
import finwallet_api.auth.ratelimit.AuthRateLimitFilter;
import finwallet_api.auth.ratelimit.AuthRateLimiter;
import finwallet_api.auth.service.AuthService;
import finwallet_api.auth.service.RefreshSessionService;
import finwallet_api.auth.service.RefreshSessionService.Credentials;
import finwallet_api.auth.service.RefreshSessionService.RefreshResult;
import finwallet_api.common.exception.AccountClosedException;
import finwallet_api.common.exception.AccountSuspendedException;
import finwallet_api.common.exception.InvalidCredentialsException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthService authService;
    private final RefreshSessionService sessions;
    private final RefreshCookie cookies;
    private final AuditService audit;
    private final AuthRateLimiter limiter;

    public AuthController(AuthService authService, RefreshSessionService sessions, RefreshCookie cookies,
                          AuditService audit, AuthRateLimiter limiter) {
        this.authService = authService;
        this.sessions = sessions;
        this.cookies = cookies;
        this.audit = audit;
        this.limiter = limiter;
    }

    @PostMapping("/login")
    public ResponseEntity<?> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        var attempt = limiter.checkAccount(http, request.normalizedEmail());
        if (attempt.retryMillis() > 0) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).contentType(MediaType.APPLICATION_JSON)
                    .header(HttpHeaders.RETRY_AFTER, AuthRateLimitFilter.retryAfter(attempt.retryMillis()))
                    .body(AuthRateLimitFilter.ERROR);
        }
        try {
            return authenticated(http, loginWithAttempt(request, attempt));
        } catch (InvalidCredentialsException failure) {
            audit.loginFailed(Reason.INVALID_CREDENTIALS);
            throw failure;
        } catch (AccountClosedException | AccountSuspendedException failure) {
            audit.loginFailed(Reason.ACCOUNT_UNAVAILABLE);
            throw failure;
        }
    }

    private Credentials loginWithAttempt(LoginRequest request, AuthRateLimiter.LoginAttempt attempt) {
        boolean failed = false;
        try {
            return authService.login(request);
        } catch (InvalidCredentialsException failure) {
            failed = true;
            throw failure;
        } finally {
            limiter.finish(attempt, failed);
        }
    }

    @PostMapping("/refresh")
    public ResponseEntity<?> refresh(@CookieValue(name = RefreshCookie.NAME, required = false) String token,
                                      HttpServletRequest request) {
        return switch (sessions.refresh(token)) {
            case RefreshResult.Rotated rotated -> authenticated(request, rotated.credentials());
            case RefreshResult.Reused reused -> {
                audit.refreshReuseDetected(reused.sessionId());
                yield rejected(request);
            }
            case RefreshResult.Rejected ignored -> {
                audit.refreshFailed();
                yield rejected(request);
            }
        };
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@CookieValue(name = RefreshCookie.NAME, required = false) String token,
                                       HttpServletRequest request) {
        sessions.logout(token);
        return ResponseEntity.noContent().header(HttpHeaders.SET_COOKIE, cookies.clear(request).toString()).build();
    }

    private ResponseEntity<LoginResponse> authenticated(HttpServletRequest request, Credentials credentials) {
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookies.issue(request, credentials.refreshToken(), credentials.expiresAt()).toString())
                .body(credentials.response());
    }

    private ResponseEntity<String> rejected(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .header(HttpHeaders.SET_COOKIE, cookies.clear(request).toString())
                .body("Invalid refresh credentials");
    }
}
