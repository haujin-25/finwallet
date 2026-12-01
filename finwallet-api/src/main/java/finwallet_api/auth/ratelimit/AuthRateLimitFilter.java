package finwallet_api.auth.ratelimit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

public final class AuthRateLimitFilter extends OncePerRequestFilter {

    private static final PathPatternRequestMatcher LOGIN =
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/login");
    private static final PathPatternRequestMatcher REFRESH =
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/refresh");

    private static final PathPatternRequestMatcher RESET =
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/reset-password");

    private static final PathPatternRequestMatcher USER_REGISTRATION =
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/users/register");
    private static final PathPatternRequestMatcher AUTH_REGISTRATION =
            PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, "/api/auth/register");

    public static final String ERROR = "{\"error\":\"Too Many Requests\",\"message\":\"Try again later\"}";

    private final AuthRateLimiter limiter;

    public AuthRateLimitFilter(AuthRateLimiter limiter) {
        this.limiter = limiter;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        boolean refresh = REFRESH.matches(request);
        long wait = 0;
        if (refresh || LOGIN.matches(request)) {
            wait = limiter.checkIp(request, refresh);
        } else if (RESET.matches(request)) {
            wait = limiter.checkResetIp(request);
        } else if (USER_REGISTRATION.matches(request) || AUTH_REGISTRATION.matches(request)) {
            wait = limiter.checkRegistrationIp(request);
        }
        if (wait > 0) {
            response.setStatus(429);
            response.setHeader(HttpHeaders.RETRY_AFTER, retryAfter(wait));
            response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write(ERROR);
            return;
        }
        chain.doFilter(request, response);
    }

    public static String retryAfter(long millis) {
        return Long.toString(Math.max(1, (millis + 999) / 1000));
    }
}
