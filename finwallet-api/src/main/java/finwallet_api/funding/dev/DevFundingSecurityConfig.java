package finwallet_api.funding.dev;

import finwallet_api.audit.service.AuditService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

@Configuration(proxyBeanMethods = false)
@Conditional(DevFundingEnabled.class)
public class DevFundingSecurityConfig {

    static final String SETTLE_PATH = "/api/dev/funding/{reference}/settle";
    static final String TOKEN_HEADER = "X-Dev-Funding-Token";
    private static final List<String> PROXY_HEADERS = List.of("Forwarded", "X-Forwarded-For",
            "X-Forwarded-Host", "X-Forwarded-Proto", "X-Forwarded-Port", "X-Forwarded-Prefix");

    @Bean
    @Order(1)
    SecurityFilterChain devFundingSecurityFilterChain(HttpSecurity http, Environment environment, AuditService audit) {
        String token = environment.getProperty("finwallet.dev.funding.token", "");
        byte[] expected = token.getBytes(StandardCharsets.UTF_8);

        var forbiddenEntryPoint = new HttpStatusEntryPoint(HttpStatus.FORBIDDEN);
        var forbiddenHandler = new AccessDeniedHandlerImpl();
        return http
                .securityMatcher(SETTLE_PATH)
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, failure) -> {
                            audit.accessDenied(request, false);
                            forbiddenEntryPoint.commence(request, response, failure);
                        })
                        .accessDeniedHandler((request, response, failure) -> {
                            audit.accessDenied(request, false);
                            forbiddenHandler.handle(request, response, failure);
                        }))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, SETTLE_PATH)
                        .access((authentication, context) -> {
                            var request = context.getRequest();
                            String provided = request.getHeader(TOKEN_HEADER);
                            return new AuthorizationDecision(DevFundingEnabled.validToken(token)
                                    && DevFundingEnabled.isLoopback(request.getRemoteAddr())
                                    && ("localhost".equalsIgnoreCase(request.getServerName())
                                        || DevFundingEnabled.isLoopback(request.getServerName())
                                        || "[::1]".equals(request.getServerName()))
                                    && PROXY_HEADERS.stream().noneMatch(header -> request.getHeader(header) != null)
                                    && provided != null
                                    && MessageDigest.isEqual(expected, provided.getBytes(StandardCharsets.UTF_8)));
                        })
                        .anyRequest().denyAll())
                .build();
    }
}
