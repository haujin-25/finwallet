package finwallet_api.auth.ratelimit;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("finwallet.auth.rate-limit")
public record RateLimitProperties(
        String keySecret,
        String namespace,
        String trustedProxies,
        Window loginIp,
        Window loginPair,
        Window loginFailures,
        Window refreshIp,
        Window forgotIp,
        Window forgotAccount,
        Window resetIp,
        Window registrationIp,
        int accountThrottleSeconds
) {
    public RateLimitProperties {
        if (keySecret == null || keySecret.length() < 32 || !namespace.matches("[a-zA-Z0-9_-]{1,40}")) {
            throw new IllegalArgumentException("Rate limiting requires a strong key secret and valid namespace");
        }
        if (accountThrottleSeconds < 1 || accountThrottleSeconds > 900) {
            throw new IllegalArgumentException("Account throttle must be between 1 and 900 seconds");
        }
    }

    public record Window(int limit, int seconds) {
        public Window {
            if (limit < 1 || limit > 100_000 || seconds < 1 || seconds > 86_400) {
                throw new IllegalArgumentException("Invalid rate-limit count or window");
            }
        }

        Window emergency() {
            return new Window(Math.min(64, Math.max(1, limit / 2)), seconds);
        }

        long millis() {
            return seconds * 1000L;
        }
    }
}
