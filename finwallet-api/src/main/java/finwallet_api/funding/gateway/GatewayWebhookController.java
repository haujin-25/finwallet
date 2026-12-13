package finwallet_api.funding.gateway;

import finwallet_api.common.observability.FinancialMetrics;
import finwallet_api.funding.dto.FundingResponse;
import finwallet_api.funding.dto.RefundResponse;
import finwallet_api.funding.entity.FundingOperation;
import finwallet_api.funding.entity.WithdrawalState;
import finwallet_api.funding.repository.FundingOperationRepository;
import finwallet_api.funding.repository.FundingProviderEventRepository;
import finwallet_api.funding.repository.WithdrawalQueries;
import finwallet_api.funding.service.FundingSettlementService;
import finwallet_gateway.protocol.GatewayProtocol;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Objects;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ConditionalOnProperty(name = "finwallet.gateway.enabled", havingValue = "true")
public class GatewayWebhookController {

    private final GatewayHttpAdapter adapter;
    private final FundingSettlementService settlement;
    private final FundingOperationRepository operations;
    private final FundingProviderEventRepository events;
    private final WithdrawalQueries clock;
    private final FinancialMetrics metrics;

    GatewayWebhookController(GatewayHttpAdapter adapter, FundingSettlementService settlement,
                             FundingOperationRepository operations, FundingProviderEventRepository events,
                             WithdrawalQueries clock, FinancialMetrics metrics) {
        this.adapter = adapter;
        this.settlement = settlement;
        this.operations = operations;
        this.events = events;
        this.clock = clock;
        this.metrics = metrics;
    }

    @PostMapping(path = "/api/webhooks/gateway", consumes = "application/json")
    public ResponseEntity<Void> receive(HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(GatewayProtocol.MAX_BODY + 1);
        if (body.length > GatewayProtocol.MAX_BODY) {
            metrics.notificationRejected();
            return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).build();
        }
        GatewayHttpAdapter.SignedMessage signed;
        GatewayProtocol.Event event;
        try {
            signed = new GatewayHttpAdapter.SignedMessage(body, singleHeader(request, GatewayProtocol.TIMESTAMP),
                    singleHeader(request, GatewayProtocol.SIGNATURE));
            event = adapter.decode(signed);
        } catch (ResponseStatusException rejected) {
            metrics.notificationRejected();
            throw rejected;
        }
        settlement.acceptEvidence(event.instructionReference(), signed);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/admin/funding/{reference}/gateway-reconcile")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<FundingResponse> reconcile(@PathVariable String reference) {
        var operation = operations.findByReference(reference)
                .filter(value -> GatewayProtocol.PROVIDER.equals(value.getProviderId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Gateway instruction not found"));
        var signed = adapter.retrieve(operation.getProviderReference());
        if (signed == null) {
            return ResponseEntity.accepted().body(FundingResponse.from(operation));
        }
        if (!reference.equals(adapter.decode(signed).instructionReference())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Gateway evidence references another instruction");
        }
        return ResponseEntity.ok(settlement.acceptEvidence(reference, signed));
    }

    @GetMapping("/api/admin/refunds/{reference}/reconciliation")
    @PreAuthorize("hasRole('ADMIN')")
    public RefundReconciliation reconcileRefund(@PathVariable String reference) {
        var refund = operations.findByReference(reference).filter(FundingOperation::isRefund)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Refund not found"));
        var original = operations.findById(refund.getOriginalFundingId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Original payment not found"));
        var local = RefundResponse.from(refund, original.getReference(), clock.now());
        boolean conflictingEvidence = events.hasConflict(reference);
        var signed = adapter.retrieve(refund.getProviderReference());
        if (signed == null) {
            boolean missing = local.status() == RefundResponse.State.COMPLETED
                    || (local.status() == RefundResponse.State.FAILED
                        && refund.getWithdrawalState() != WithdrawalState.CANCELLED);
            return new RefundReconciliation(local, null, missing ? "MISSING_PROVIDER_OUTCOME" : "NO_PROVIDER_OUTCOME",
                    conflictingEvidence);
        }
        var event = adapter.decode(signed);
        boolean linked = reference.equals(event.instructionReference())
                && refund.getProviderReference().equals(event.transactionReference())
                && Objects.equals(refund.getOriginalProviderReference(), event.originalTransactionReference())
                && refund.getAmount() == event.amount() && refund.getCurrency().equals(event.currency())
                && refund.getMerchantAccount().equals(event.merchantAccount())
                && refund.getOperationType().name().equals(event.direction());
        String comparison;
        if (!linked) {
            comparison = "INSTRUCTION_MISMATCH";
        } else if (Objects.equals(refund.getProviderEventReference(), event.eventId())
                && ((local.status() == RefundResponse.State.COMPLETED && "SUCCESS".equals(event.outcome()))
                    || (local.status() == RefundResponse.State.FAILED && "DEFINITIVE_FAILURE".equals(event.outcome())))) {
            comparison = "MATCH";
        } else if (local.status() == RefundResponse.State.COMPLETED || local.status() == RefundResponse.State.FAILED) {
            comparison = "TERMINAL_MISMATCH";
        } else {
            comparison = "PROVIDER_OUTCOME_NOT_APPLIED";
        }
        return new RefundReconciliation(local, event.outcome(), comparison, conflictingEvidence);
    }

    public record RefundReconciliation(RefundResponse refund, String providerOutcome, String comparison,
                                       boolean conflictingEvidence) {}

    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Void> gatewayError(ResponseStatusException failure) {
        return ResponseEntity.status(failure.getStatusCode()).build();
    }

    private static String singleHeader(HttpServletRequest request, String name) {
        var values = request.getHeaders(name);
        if (!values.hasMoreElements()) {
            return null;
        }
        String value = values.nextElement();
        return values.hasMoreElements() ? null : value;
    }
}
