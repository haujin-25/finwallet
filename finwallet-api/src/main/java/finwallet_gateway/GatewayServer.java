package finwallet_gateway;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import finwallet_gateway.protocol.GatewayProtocol;
import finwallet_gateway.protocol.GatewayProtocol.Acknowledgment;
import finwallet_gateway.protocol.GatewayProtocol.Payment;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.util.UUID;
import org.slf4j.MDC;
import finwallet_api.common.observability.OperationalLog;
import finwallet_api.common.observability.OperationalTracing;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import finwallet_api.common.observability.TechnicalMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.TimeUnit;
import static finwallet_api.common.observability.OperationalLog.*;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.net.ssl.SSLContext;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.core.JacksonException;

/** Standalone HTTP simulator. Its database and outbox have no access to the FinWallet ledger. */
public final class GatewayServer implements AutoCloseable {

    public enum Scenario { SUCCESS, FAILURE, DELAYED, TIMEOUT, DUPLICATE, OUT_OF_ORDER, CONFLICT }

    private static final Logger log = LoggerFactory.getLogger(GatewayServer.class);
    private static final String PATH = "/payments";

    private final HttpServer server;
    private final GatewayStore store;
    private final JdbcTemplate readinessJdbc;
    private final MeterRegistry meters;
    private final URI callback;
    private final String merchant;
    private final String apiSecret;
    private final String webhookSecret;
    private final Supplier<Scenario> scenario;
    private final Duration delay;
    private final Duration retryBase;
    private final int maxAttempts;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final java.util.concurrent.ExecutorService requests = Executors.newFixedThreadPool(4);
    private final java.util.concurrent.ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();

    public GatewayServer(DataSource dataSource, InetSocketAddress address, URI callback, String merchant,
                         String apiSecret, String webhookSecret, Supplier<Scenario> scenario,
                         Duration delay, Duration retryBase, int maxAttempts) throws IOException {
        this(dataSource, address, callback, merchant, apiSecret, webhookSecret, scenario,
                delay, retryBase, maxAttempts, null, null);
    }

    GatewayServer(DataSource dataSource, InetSocketAddress address, URI callback, String merchant,
                  String apiSecret, String webhookSecret, Supplier<Scenario> scenario,
                  Duration delay, Duration retryBase, int maxAttempts, SSLContext tls, MeterRegistry meters) throws IOException {
        if (tls == null && (address.isUnresolved() || !address.getAddress().isLoopbackAddress())) {
            throw new IllegalArgumentException("Gateway listeners outside loopback require TLS");
        }
        GatewayProtocol.requireSecrets(apiSecret, webhookSecret);
        GatewayProtocol.requireLocalHttpOrHttps(callback.toString());
        if (!GatewayProtocol.identifier(merchant, 100) || maxAttempts < 1 || maxAttempts > 10
                || delay.isNegative() || delay.compareTo(Duration.ofDays(1)) > 0
                || retryBase.toMillis() < 1 || retryBase.compareTo(Duration.ofSeconds(60)) > 0) {
            throw new IllegalArgumentException("Invalid gateway settings");
        }
        this.store = new GatewayStore(dataSource);
        this.meters = meters;
        this.callback = callback;
        this.merchant = merchant;
        this.apiSecret = apiSecret;
        this.webhookSecret = webhookSecret;
        this.scenario = scenario;
        this.delay = delay;
        this.retryBase = retryBase;
        this.maxAttempts = maxAttempts;
        if (tls == null) {
            server = HttpServer.create(address, 32);
        } else {
            var https = HttpsServer.create(address, 32);
            https.setHttpsConfigurator(new HttpsConfigurator(tls));
            server = https;
        }
        readinessJdbc = new JdbcTemplate(dataSource);
        readinessJdbc.setQueryTimeout(2);
        server.createContext("/health/ready", this::readiness);
        server.createContext(PATH, this::handle);
        server.createContext("/refunds", this::handle);
        server.setExecutor(requests);
    }

    public void start(boolean automaticDelivery) {
        server.start();
        if (automaticDelivery) {
            worker.scheduleWithFixedDelay(this::deliverDue, 0, 250, TimeUnit.MILLISECONDS);
        }
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public void deliverDue() {
        long started = System.nanoTime();
        String completion = "completed";
        try {
            store.retireExhausted(maxAttempts);
            for (int i = 0; i < 20; i++) {
                var job = store.claim(maxAttempts);
                if (job.isEmpty()) {
                    break;
                }
                try (var context = scope(null, null);
                     var trace = OperationalTracing.start(Origin.gateway, OperationalTracing.Operation.callback,
                             SpanKind.CLIENT, Context.root())) {
                    dispatch(job.get(), trace);
                }
            }
        } catch (RuntimeException failure) {
            completion = "error";
            log.warn("Gateway outbox sweep failed ({})", failure.getClass().getSimpleName());
        } finally {
            recordTimer("finwallet.gateway.scheduled", "outbox", completion, started);
        }
    }

    private void dispatch(GatewayStore.Delivery job, OperationalTracing.Boundary trace) {
        int code = 503;
        long started = System.nanoTime();
        Result outcome;
        try {
            var builder = HttpRequest.newBuilder(callback).timeout(Duration.ofSeconds(3))
                    .header("Content-Type", "application/json");
            String sentAt = Long.toString(Instant.now().getEpochSecond());
            var request = builder.header(GatewayProtocol.TIMESTAMP, sentAt)
                    .header(GatewayProtocol.SIGNATURE, GatewayProtocol.sign(webhookSecret, sentAt, job.payload()))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(job.payload())).build();
            var response = client.send(request, HttpResponse.BodyHandlers.discarding());
            code = response.statusCode();
            trace.httpStatus(code);
            TechnicalMetrics.gatewayRequest(meters, TechnicalMetrics.Operation.callback, started, code, null);
            outcome = httpOutcome(code);
            var upstreamIds = response.headers().allValues(REQUEST_HEADER);
            String upstream = upstreamIds.size() == 1 ? upstreamIds.getFirst() : null;
            if (valid(upstream)) MDC.put("downstreamRequestId", upstream);
        } catch (IOException unavailable) {
            trace.failed();
            TechnicalMetrics.gatewayRequest(meters, TechnicalMetrics.Operation.callback, started, null, unavailable);
            outcome = Result.unavailable;
        } catch (InterruptedException interrupted) {
            trace.failed();
            TechnicalMetrics.gatewayRequest(meters, TechnicalMetrics.Operation.callback, started, null, interrupted);
            Thread.currentThread().interrupt();
            return;
        }
        emit(Origin.gateway, LogEvent.gateway_callback, Operation.callback, outcome, started,
                outcome == Result.unavailable ? null : code);
        boolean delivered = code >= 200 && code < 300;
        boolean transientFailure = code == 408 || code == 429 || code >= 500;
        boolean dead = !delivered && (!transientFailure || job.attempt() >= maxAttempts);
        long backoff = Math.min(60_000, retryBase.toMillis() * (1L << (job.attempt() - 1)));
        store.finish(job, delivered, dead, backoff);
    }

    private void readiness(HttpExchange exchange) throws IOException {
        try (exchange) {
            if (!"/health/ready".equals(exchange.getRequestURI().getPath())
                    || !"GET".equals(exchange.getRequestMethod())) {
                reply(exchange, 404, null);
                return;
            }
            reply(exchange, ready() ? 200 : 503, null);
        }
    }

    boolean ready() {
        try {
            readinessJdbc.queryForList("SELECT 1 FROM gateway_payments LIMIT 0");
            return true;
        } catch (org.springframework.dao.DataAccessException unavailable) {
            return false;
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        String requestId = UUID.randomUUID().toString();
        boolean authenticated = GatewayProtocol.equal("Bearer " + apiSecret,
                exchange.getRequestHeaders().getFirst("Authorization"));
        var values = exchange.getRequestHeaders().get(OperationalLog.CORRELATION_HEADER);
        String parent = authenticated && values != null && values.size() == 1 ? values.getFirst() : null;
        long start = System.nanoTime();
        var operationName = switch (exchange.getRequestMethod()) {
            case "GET" -> OperationalTracing.Operation.retrieve;
            case "POST" -> OperationalTracing.Operation.dispatch;
            default -> OperationalTracing.Operation.http;
        };
        try (var scope = OperationalLog.scope(requestId, parent);
             var trace = OperationalTracing.start(Origin.gateway, operationName, SpanKind.SERVER,
                     OperationalTracing.authenticatedParent(authenticated, exchange.getRequestHeaders().get("traceparent")));
             exchange) {
            exchange.getResponseHeaders().set(OperationalLog.REQUEST_HEADER, requestId);
            exchange.getResponseHeaders().set(OperationalLog.CORRELATION_HEADER, correlationId());
            try {
                handlePayment(exchange, authenticated);
            } finally {
                int status = exchange.getResponseCode();
                trace.httpStatus(status);
                String operation = "POST".equals(exchange.getRequestMethod()) ? "submit"
                        : "GET".equals(exchange.getRequestMethod()) ? "lookup" : "other";
                recordTimer("finwallet.gateway.http.server", operation,
                        status < 0 ? "transport_error" : status / 100 + "xx", start);
                emit(Origin.gateway, LogEvent.http_completed, Operation.http,
                        status < 0 ? Result.failed : httpOutcome(status), start, status < 0 ? null : status);
            }
        }
    }

    private void handlePayment(HttpExchange exchange, boolean authenticated) throws IOException {
        if (!authenticated) {
            reply(exchange, 401, null);
            return;
        }
        try {
            String path = exchange.getRequestURI().getPath();
            if ((PATH.equals(path) || "/refunds".equals(path)) && "POST".equals(exchange.getRequestMethod())) {
                initiate(exchange, "/refunds".equals(path));
            } else if (path.startsWith(PATH + "/") && "GET".equals(exchange.getRequestMethod())) {
                String reference = path.substring(PATH.length() + 1);
                if (!GatewayProtocol.identifier(reference, 80)) {
                    reply(exchange, 404, null);
                    return;
                }
                var canonical = store.canonical(reference);
                if (canonical.isPresent()) {
                    String sentAt = Long.toString(Instant.now().getEpochSecond());
                    exchange.getResponseHeaders().set(GatewayProtocol.TIMESTAMP, sentAt);
                    exchange.getResponseHeaders().set(GatewayProtocol.SIGNATURE,
                            GatewayProtocol.sign(webhookSecret, sentAt, canonical.get()));
                    reply(exchange, 200, canonical.get());
                } else {
                    reply(exchange, 204, null);
                }
            } else {
                reply(exchange, 404, null);
            }
        } catch (JacksonException malformed) {
            reply(exchange, 400, null);
        } catch (RuntimeException failure) {
            reply(exchange, 503, null);
        }
    }

    private void initiate(HttpExchange exchange, boolean refund) throws IOException {
        byte[] raw = exchange.getRequestBody().readNBytes(GatewayProtocol.MAX_BODY + 1);
        if (raw.length > GatewayProtocol.MAX_BODY) {
            reply(exchange, 413, null);
            return;
        }
        Payment payment = GatewayProtocol.JSON.readValue(raw, Payment.class);
        if (payment == null || !payment.validFor(merchant) || refund != (payment.originalTransactionReference() != null)) {
            reply(exchange, 400, null);
            return;
        }
        if (!store.accept(payment, scenario.get(), delay)) {
            reply(exchange, 409, null);
            return;
        }
        reply(exchange, 202, GatewayProtocol.JSON.writeValueAsBytes(
                new Acknowledgment(payment.transactionReference(), payment.instructionReference())));
    }

    private void recordTimer(String name, String operation, String result, long started) {
        if (meters == null) return;
        try {
            meters.timer(name, "operation", operation, "result", result)
                    .record(System.nanoTime() - started, TimeUnit.NANOSECONDS);
        } catch (RuntimeException ignored) {
            // Telemetry cannot change the response or outbox result.
        }
    }

    private static void reply(HttpExchange exchange, int status, byte[] body) throws IOException {
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        if (body == null) {
            exchange.sendResponseHeaders(status, -1);
            return;
        }
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    @Override
    public void close() {
        server.stop(0);
        worker.shutdownNow();
        requests.shutdownNow();
        client.close();
    }
}
