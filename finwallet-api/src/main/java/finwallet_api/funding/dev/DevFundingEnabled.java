package finwallet_api.funding.dev;

import java.util.Arrays;
import java.util.Set;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.core.env.Environment;

public final class DevFundingEnabled implements Condition {

    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");

    static boolean isLoopback(String address) {
        return address != null && LOOPBACK.contains(address);
    }

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        return enabled(context.getEnvironment());
    }

    public static boolean settlementAvailable(Environment environment) {
        return enabled(environment) && validToken(environment.getProperty("finwallet.dev.funding.token", ""));
    }

    static boolean validToken(String token) {
        return token.length() >= 32 && !token.isBlank();
    }

    private static boolean enabled(Environment environment) {
        String[] profiles = environment.getActiveProfiles();
        // Refuse mixed deployments and require an explicitly active profile.
        return "local".equals(environment.getProperty("finwallet.deployment-mode"))
                && isLoopback(environment.getProperty("server.address"))
                && profiles.length > 0
                && Arrays.stream(profiles).allMatch(profile -> "local".equals(profile) || "test".equals(profile))
                && "true".equalsIgnoreCase(environment.getProperty("finwallet.dev.funding.enabled"));
    }
}
