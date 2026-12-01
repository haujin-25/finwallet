package finwallet_gateway;

import finwallet_gateway.protocol.GatewayProtocol;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Map;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

public final class GatewayApplication {

    private GatewayApplication() {}

    public static void main(String[] args) throws Exception {
        Map<String, String> env = System.getenv();
        String outbound = required(env, "GATEWAY_API_SECRET");
        String webhook = required(env, "GATEWAY_WEBHOOK_SECRET");
        GatewayProtocol.requireSecrets(outbound, webhook);
        var location = new DriverManagerDataSource(required(env, "GATEWAY_DB_URL"),
                required(env, "GATEWAY_DB_USER"), env.getOrDefault("GATEWAY_DB_PASSWORD", ""));
        if (Boolean.parseBoolean(env.getOrDefault("GATEWAY_FLYWAY_ENABLED", "true"))) {
            Flyway.configure().dataSource(location).locations("classpath:gateway/db/migration").load().migrate();
        }
        var tls = env.containsKey("GATEWAY_TLS_KEYSTORE")
                ? GatewayTls.fromPkcs12(required(env, "GATEWAY_TLS_KEYSTORE"),
                        required(env, "GATEWAY_TLS_PASSWORD").toCharArray())
                : null;
        var scenario = GatewayServer.Scenario.valueOf(env.getOrDefault("GATEWAY_SCENARIO", "SUCCESS"));
        var server = new GatewayServer(location, new InetSocketAddress(env.getOrDefault("GATEWAY_BIND_ADDRESS", "127.0.0.1"),
                Integer.parseInt(env.getOrDefault("GATEWAY_PORT", "8090"))),
                GatewayProtocol.requireLocalHttpOrHttps(required(env, "GATEWAY_WEBHOOK_URL")),
                env.getOrDefault("GATEWAY_MERCHANT", "FINWALLET_DEMO"), outbound, webhook, () -> scenario,
                Duration.parse(env.getOrDefault("GATEWAY_DELAY", "PT5S")),
                Duration.parse(env.getOrDefault("GATEWAY_RETRY_BASE", "PT1S")),
                Integer.parseInt(env.getOrDefault("GATEWAY_MAX_ATTEMPTS", "8")), tls);
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
        server.start(true);
    }

    private static String required(Map<String, String> env, String key) {
        String value = env.get(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " must be configured");
        }
        return value;
    }
}
