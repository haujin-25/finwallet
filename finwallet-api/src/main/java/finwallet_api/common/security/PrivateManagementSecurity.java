package finwallet_api.common.security;

import finwallet_api.common.observability.ManagementToken;
import finwallet_api.common.observability.ManagementAccess;
import java.util.Set;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

@Configuration(proxyBeanMethods = false)
class PrivateManagementSecurity {
    private static final Set<String> ENDPOINTS = Set.of("/actuator/prometheus", "/actuator/health",
            "/actuator/health/liveness", "/actuator/health/readiness");

    @Bean
    @Order(0)
    SecurityFilterChain managementChain(HttpSecurity http, Environment environment) throws Exception {
        int configured = environment.getProperty("management.server.port", Integer.class, -1);
        if (configured >= 0) {
            String address = environment.getProperty("management.server.address", "127.0.0.1");
            boolean tls = environment.getProperty("management.server.ssl.enabled", Boolean.class,
                    environment.getProperty("server.ssl.enabled", Boolean.class, false));
            ManagementAccess.validate(address, tls);
        }
        ManagementToken token = configured >= 0
                ? ManagementToken.load(environment.getProperty("finwallet.management.token"),
                        environment.getProperty("FINWALLET_MANAGEMENT_TOKEN_FILE")) : null;
        return http.securityMatcher("/actuator", "/actuator/**")
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(errors -> errors.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.FORBIDDEN)))
                .authorizeHttpRequests(auth -> auth.anyRequest().access((principal, context) -> {
                    var request = context.getRequest();
                    int boundPort = environment.getProperty("local.management.port", Integer.class, -1);
                    var headers = request.getHeaders("Authorization");
                    String header = headers.hasMoreElements() ? headers.nextElement() : null;
                    return new AuthorizationDecision(token != null && request.getLocalPort() == boundPort
                            && ManagementAccess.permits(request.getLocalAddr(), request.getRemoteAddr(), request.getRequestURI())
                            && "GET".equals(request.getMethod()) && ENDPOINTS.contains(request.getRequestURI())
                            && !headers.hasMoreElements() && token.accepts(header));
                })).build();
    }
}
