package finwallet_api.transfer.controller;

import finwallet_api.common.observability.FinancialMetrics;
import static finwallet_api.common.observability.OperationalLog.*;
import finwallet_api.audit.dto.AuditEvent.Reason;
import finwallet_api.audit.service.AuditService;
import finwallet_api.common.exception.CurrencyMismatchException;
import finwallet_api.common.exception.IdempotencyConflictException;
import finwallet_api.common.exception.InactiveWalletException;
import finwallet_api.common.exception.InsufficientFundsException;
import finwallet_api.common.exception.ResourceNotFoundException;
import finwallet_api.common.exception.SelfTransferException;
import finwallet_api.common.security.UserPrincipal;
import finwallet_api.transfer.dto.TransferRequest;
import finwallet_api.transfer.dto.TransferResponse;
import finwallet_api.transfer.risk.TransferLimitException;
import finwallet_api.transfer.service.TransferService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/transfers")
public class TransferController {

    private final TransferService transferService;

    private final AuditService audit;
    private final FinancialMetrics metrics;

    public TransferController(TransferService transferService, AuditService audit, FinancialMetrics metrics) {
        this.transferService = transferService;
        this.audit = audit;
        this.metrics = metrics;
    }

    @PostMapping
    public ResponseEntity<TransferResponse> transfer(
            @Valid @RequestBody TransferRequest request,
            Authentication authentication
    ) {
        UserPrincipal principal = (UserPrincipal) authentication.getPrincipal();
        long started = System.nanoTime();
        metrics.transferAttempt();
        TransferResponse response;
        try {
            response = transferService.transfer(principal.id(), request);
        } catch (RuntimeException rejection) {
            Reason reason;
            try {
                reason = rejectionReason(rejection);
            } catch (RuntimeException unexpected) {
                metrics.transferRequest(FinancialMetrics.RequestResult.failed, started);
                emit(Origin.backend, LogEvent.transfer, Operation.post_transfer, Result.failed, started, null);
                throw unexpected;
            }
            emit(Origin.backend, LogEvent.transfer, Operation.post_transfer,
                    reason == Reason.IDEMPOTENCY_CONFLICT ? Result.conflict : Result.rejected, started, null);
            metrics.transferRequest(switch (reason) {
                case IDEMPOTENCY_CONFLICT -> FinancialMetrics.RequestResult.conflict;
                case INSUFFICIENT_FUNDS -> FinancialMetrics.RequestResult.insufficient_funds;
                default -> FinancialMetrics.RequestResult.rejected;
            }, started);
            audit.transferRejected(principal.id(), reason);
            throw rejection;
        }
        metrics.transferRequest(FinancialMetrics.RequestResult.accepted, started);
        // Return 201 for new transfers; idempotent replays from existing DB record also return 201
        // (the client already received 201 on the original request; replays are indistinguishable)
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    private static Reason rejectionReason(RuntimeException rejection) {
        return switch (rejection) {
            case ResourceNotFoundException ignored -> Reason.WALLET_NOT_FOUND;
            case InactiveWalletException ignored -> Reason.INACTIVE_WALLET;
            case SelfTransferException ignored -> Reason.SELF_TRANSFER;
            case CurrencyMismatchException ignored -> Reason.CURRENCY_MISMATCH;
            case InsufficientFundsException ignored -> Reason.INSUFFICIENT_FUNDS;
            case IdempotencyConflictException ignored -> Reason.IDEMPOTENCY_CONFLICT;
            case TransferLimitException ignored -> Reason.TRANSFER_LIMIT;
            case ArithmeticException ignored -> Reason.BALANCE_OVERFLOW;
            default -> throw rejection;
        };
    }
}
