package finwallet_gateway;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import finwallet_api.common.observability.ManagementToken;
import finwallet_api.common.observability.ManagementAccess;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import javax.net.ssl.SSLContext;

/** The simulator is a standalone JDK server, not a Boot application. */
final class GatewayManagement implements AutoCloseable {
    private final HttpServer listener;
    private final java.util.concurrent.ExecutorService executor = Executors.newSingleThreadExecutor();

    GatewayManagement(int port, ManagementToken credential, SSLContext tls, GatewayServer gateway,
                      PrometheusMeterRegistry registry) throws IOException {
        this("127.0.0.1", port, credential, tls, gateway, registry);
    }

    GatewayManagement(String bindAddress, int port, ManagementToken credential, SSLContext tls, GatewayServer gateway,
                      PrometheusMeterRegistry registry) throws IOException {
        ManagementAccess.validate(bindAddress, tls != null);
        var address = new InetSocketAddress(bindAddress, port);
        if (tls == null) {
            listener = HttpServer.create(address, 4);
        } else {
            var https = HttpsServer.create(address, 4);
            https.setHttpsConfigurator(new HttpsConfigurator(tls));
            listener = https;
        }
        listener.setExecutor(executor);
        listener.createContext("/", exchange -> {
            try (exchange) {
                var headers = exchange.getRequestHeaders().get("Authorization");
                if (!ManagementAccess.permits(bindAddress, exchange.getRemoteAddress().getAddress().getHostAddress(),
                        exchange.getRequestURI().getPath())
                        || headers == null || headers.size() != 1 || !credential.accepts(headers.getFirst())) {
                    exchange.sendResponseHeaders(403, -1);
                    return;
                }
                if (!"GET".equals(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(405, -1);
                    return;
                }
                switch (exchange.getRequestURI().getPath()) {
                    case "/health/live" -> exchange.sendResponseHeaders(200, -1);
                    case "/health/ready" -> exchange.sendResponseHeaders(gateway.ready() ? 200 : 503, -1);
                    case "/metrics" -> scrape(exchange, registry);
                    default -> exchange.sendResponseHeaders(404, -1);
                }
            }
        });
    }

    void start() {
        listener.start();
    }

    int port() {
        return listener.getAddress().getPort();
    }

    private static void scrape(HttpExchange exchange, PrometheusMeterRegistry registry) throws IOException {
        var bytes = registry.scrape().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    @Override
    public void close() {
        listener.stop(0);
        executor.shutdownNow();
    }
}
