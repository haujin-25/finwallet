package finwallet_api.auth.service;

import java.net.URI;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
final class PasswordResetLink {

    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");
    private final URI page;

    PasswordResetLink(@Value("${finwallet.auth.recovery.frontend-origin}") String configuredOrigin) {
        URI origin;
        try {
            origin = URI.create(configuredOrigin);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid password recovery frontend origin");
        }
        String host = origin.getHost();
        if (host == null || origin.getUserInfo() != null || origin.getRawQuery() != null
                || origin.getRawFragment() != null || origin.getPort() == 0 || origin.getPort() > 65535
                || (!origin.getPath().isEmpty() && !"/".equals(origin.getPath()))
                || !("https".equals(origin.getScheme())
                     || ("http".equals(origin.getScheme()) && LOOPBACK.contains(host)))) {
            throw new IllegalArgumentException("Password recovery requires an HTTPS or loopback HTTP origin");
        }
        this.page = origin.resolve("/reset-password");
    }

    URI withToken(String token) {
        return URI.create(page.toASCIIString() + "#token=" + token);
    }
}
