package finwallet_api.funding.gateway;

import finwallet_api.common.observability.OperationalLog;
import finwallet_api.common.observability.OperationalTracing;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import finwallet_api.common.observability.TechnicalMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import static finwallet_api.common.observability.OperationalLog.*;
import finwallet_api.funding.entity.FundingType;
import finwallet_api.funding.provider.PaymentProvider;
import finwallet_gateway.protocol.GatewayProtocol;
import finwallet_gateway.protocol.GatewayProtocol.Acknowledgment;
import finwallet_gateway.protocol.GatewayProtocol.Event;
import finwallet_gateway.protocol.GatewayProtocol.Payment;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;

@Component
@ConditionalOnProperty(name = "finwallet.gateway.enabled", havingValue = "true")
public class GatewayHttpAdapter implements PaymentProvider, DisposableBean {

    private final GatewaySettings settings;
    private final URI payments;
    private final HttpClient client;
    private final MeterRegistry meters;

    GatewayHttpAdapter(GatewaySettings settings, MeterRegistry meters, @Value("${finwallet.deployment-mode:production}") String mode) {
        if (!"local".equals(mode) || !GatewayProtocol.identifier(settings.merchant(), 100)) {
            throw new IllegalArgumentException("The HTTP payment simulator requires explicit local deployment mode and a merchant");
        }
        GatewayProtocol.requireSecrets(settings.apiSecret(), settings.webhookSecret());
        URI base = GatewayProtocol.requireLocalHttpOrHttps(settings.baseUrl());
        if (!base.getPath().isEmpty() && !"/".equals(base.getPath())) {
            throw new IllegalArgumentException("Gateway base URL must be an origin");
        }
        this.settings = settings;
        this.meters = meters;
        this.payments = base.resolve("/payments");
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    }

    @Override
    public String id() {
        return GatewayProtocol.PROVIDER;
    }

    @Override
    public Confirmation verify(Instruction instruction, Evidence evidence) {
        if (!(evidence instanceof SignedMessage message)) {
            return Confirmation.withoutEvidence(Verification.UNVERIFIED);
        }
        try {
            Event event = decode(message);
            return new Confirmation(event.transactionReference(), event.eventId(), event.amount(), event.currency(),
                    FundingType.valueOf(event.direction()), event.merchantAccount(), Instant.parse(event.occurredAt()),
                    Verification.VERIFIED, Outcome.valueOf(event.outcome()), event.originalTransactionReference());
        } catch (ResponseStatusException invalid) {
            return Confirmation.withoutEvidence(Verification.UNVERIFIED);
        }
    }

    Event decode(SignedMessage message) {
        if (!GatewayProtocol.verify(settings.webhookSecret(), message.sentAt(), message.signature(),
                message.body(), Instant.now())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid gateway signature");
        }
        try {
            Event event = GatewayProtocol.JSON.readValue(message.body(), Event.class);
            if (event == null || !event.valid()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid gateway event");
            }
            Instant.parse(event.occurredAt());
            return event;
        } catch (JacksonException | DateTimeParseException malformed) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid gateway event");
        }
    }

    boolean initiate(Payment payment) {
        URI endpoint = payment.originalTransactionReference() == null ? payments : payments.resolve("/refunds");
        var request = request(endpoint).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(GatewayProtocol.JSON.writeValueAsBytes(payment)));
        try {
            var response = send(request, Operation.dispatch);
            if (response.statusCode() != 202 || response.body().length > GatewayProtocol.MAX_BODY) {
                return false;
            }
            var ack = GatewayProtocol.JSON.readValue(response.body(), Acknowledgment.class);
            return ack != null && payment.transactionReference().equals(ack.transactionReference())
                    && payment.instructionReference().equals(ack.instructionReference());
        } catch (IOException | JacksonException unavailable) {
            return false;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    SignedMessage retrieve(String transactionReference) {
        var request = request(payments.resolve("/payments/" + transactionReference)).GET();
        try {
            var response = send(request, Operation.retrieve);
            if (response.statusCode() == 204 || response.statusCode() == 404) {
                return null;
            }
            if (response.statusCode() != 200 || response.body().length > GatewayProtocol.MAX_BODY) {
                throw gatewayUnavailable();
            }
            return new SignedMessage(response.body(), response.headers().firstValue(GatewayProtocol.TIMESTAMP).orElse(null),
                    response.headers().firstValue(GatewayProtocol.SIGNATURE).orElse(null));
        } catch (IOException unavailable) {
            throw gatewayUnavailable();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw gatewayUnavailable();
        }
    }

    private HttpRequest.Builder request(URI destination) {
        var request = HttpRequest.newBuilder(destination).timeout(Duration.ofSeconds(3))
                .header("Authorization", "Bearer " + settings.apiSecret());
        String correlation = correlationId();
        if (valid(correlation)) request.header(OperationalLog.CORRELATION_HEADER, correlation);
        return request;
    }

    private HttpResponse<byte[]> send(HttpRequest.Builder request, Operation operation)
            throws IOException, InterruptedException {
        long start = System.nanoTime();
        try (var trace = OperationalTracing.start(Origin.backend,
                OperationalTracing.Operation.valueOf(operation.name()), SpanKind.CLIENT, Context.current())) {
            OperationalTracing.inject(request);
            try {
                var response = client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
                trace.httpStatus(response.statusCode());
                TechnicalMetrics.gatewayRequest(meters, TechnicalMetrics.Operation.valueOf(operation.name()),
                        start, response.statusCode(), null);
                emit(Origin.backend, LogEvent.gateway_request, operation, httpOutcome(response.statusCode()),
                        start, response.statusCode());
                return response;
            } catch (IOException | InterruptedException failure) {
                trace.failed();
                TechnicalMetrics.gatewayRequest(meters, TechnicalMetrics.Operation.valueOf(operation.name()),
                        start, null, failure);
                emit(Origin.backend, LogEvent.gateway_request, operation,
                        failure instanceof InterruptedException ? Result.interrupted : Result.unavailable, start, null);
                throw failure;
            }
        }
    }

    private static ResponseStatusException gatewayUnavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Gateway evidence unavailable");
    }

    @Override
    public void destroy() {
        client.close();
    }

    record SignedMessage(byte[] body, String sentAt, String signature) implements Evidence {}
}
