package finwallet_api.auth.controller;

import finwallet_api.audit.service.AuditService;
import finwallet_api.auth.dto.ForgotPasswordRequest;
import finwallet_api.auth.dto.ResetPasswordRequest;
import finwallet_api.auth.ratelimit.AuthRateLimiter;
import finwallet_api.auth.service.PasswordRecoveryService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
class PasswordRecoveryController {

    private final PasswordRecoveryService recovery;
    private final AuthRateLimiter limiter;
    private final AuditService audit;

    PasswordRecoveryController(PasswordRecoveryService recovery, AuthRateLimiter limiter, AuditService audit) {
        this.recovery = recovery;
        this.limiter = limiter;
        this.audit = audit;
    }

    @PostMapping("/forgot-password")
    ResponseEntity<Map<String, String>> forgot(@Valid @RequestBody ForgotPasswordRequest input,
                                               HttpServletRequest request) {
        String email = input.normalizedEmail();
        if (limiter.allowForgotPassword(request, email)) {
            audit.passwordResetRequested();
            recovery.request(email);
        }
        return ResponseEntity.accepted().body(Map.of("message", "If the account is eligible, a reset link will be sent."));
    }

    @PostMapping("/reset-password")
    ResponseEntity<?> reset(@Valid @RequestBody ResetPasswordRequest input) {
        if (recovery.reset(input.token(), input.newPassword())) {
            return ResponseEntity.noContent().build();
        }
        audit.passwordResetRejected();
        return ResponseEntity.badRequest().body(Map.of("error", "Bad Request", "message", "Invalid or expired reset token"));
    }
}
