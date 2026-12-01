package finwallet_api.auth.controller;

import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

@Component
class RefreshCookie {

    static final String NAME = "finwallet_refresh";
    private static final Set<String> LOOPBACK_HOSTS = Set.of("localhost", "127.0.0.1", "::1", "[::1]");
    private static final Set<String> LOOPBACK_ADDRESSES = Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");

    private final boolean allowInsecureLocalhost;

    RefreshCookie(@Value("${finwallet.auth.allow-insecure-localhost-cookie}") boolean allowInsecureLocalhost) {
        this.allowInsecureLocalhost = allowInsecureLocalhost;
    }

    ResponseCookie issue(HttpServletRequest request, String token, OffsetDateTime expiresAt) {
        Duration remaining = Duration.between(OffsetDateTime.now(), expiresAt);
        long seconds = remaining.isNegative() ? 0 : remaining.getSeconds() + (remaining.getNano() > 0 ? 1 : 0);
        return build(request, token, seconds);
    }

    ResponseCookie clear(HttpServletRequest request) {
        return build(request, "", 0);
    }

    private ResponseCookie build(HttpServletRequest request, String token, long seconds) {
        boolean insecureLocal = allowInsecureLocalhost && !request.isSecure()
                && LOOPBACK_HOSTS.contains(request.getServerName())
                && LOOPBACK_ADDRESSES.contains(request.getRemoteAddr());
        return ResponseCookie.from(NAME, token).path(request.getContextPath() + "/api/auth")
                .httpOnly(true).secure(!insecureLocal).sameSite("Strict").maxAge(seconds).build();
    }
}
