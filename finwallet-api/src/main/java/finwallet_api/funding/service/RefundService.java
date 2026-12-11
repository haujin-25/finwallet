package finwallet_api.funding.service;

import finwallet_api.common.observability.FinancialMetrics;
import static finwallet_api.common.observability.OperationalLog.*;

import finwallet_api.audit.service.AuditService;
import finwallet_api.common.exception.IdempotencyConflictException;
import finwallet_api.common.exception.InactiveWalletException;
import finwallet_api.common.exception.InsufficientFundsException;
import finwallet_api.common.exception.ResourceNotFoundException;
import finwallet_api.funding.dto.RefundRequest;
import finwallet_api.funding.dto.RefundResponse;
import finwallet_api.funding.entity.FundingOperation;
import finwallet_api.funding.entity.FundingStatus;
import finwallet_api.funding.entity.FundingType;
import finwallet_api.funding.gateway.GatewaySettings;
import finwallet_api.funding.repository.FundingOperationRepository;
import finwallet_api.funding.repository.WithdrawalQueries;
import finwallet_api.wallet.repository.WalletRepository;
import finwallet_gateway.protocol.GatewayProtocol;
import java.math.BigDecimal;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class RefundService {

    private final FundingOperationRepository operations;
    private final WalletRepository wallets;
    private final WithdrawalQueries clock;
    private final WithdrawalProperties timeouts;
    private final GatewaySettings gateway;
    private final AuditService audit;
    private final FinancialMetrics metrics;

    RefundService(FundingOperationRepository operations, WalletRepository wallets, WithdrawalQueries clock,
                  WithdrawalProperties timeouts, GatewaySettings gateway, AuditService audit, FinancialMetrics metrics) {
        this.operations = operations;
        this.wallets = wallets;
        this.clock = clock;
        this.timeouts = timeouts;
        this.gateway = gateway;
        this.audit = audit;
        this.metrics = metrics;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RefundResponse refundDeposit(long actor, String original, RefundRequest request) {
        return request(actor, original, request, FundingType.DEPOSIT);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    @PreAuthorize("hasRole('ADMIN')")
    public RefundResponse returnPayout(long actor, String original, RefundRequest request) {
        return request(actor, original, request, FundingType.WITHDRAWAL);
    }

    @Transactional(readOnly = true)
    public RefundResponse get(long owner, String reference) {
        Long wallet = wallets.findIdByUserId(owner).orElseThrow(RefundService::notFound);
        FundingOperation refund = operations.findByWalletIdAndReference(wallet, reference)
                .filter(FundingOperation::isRefund).orElseThrow(RefundService::notFound);
        var original = operations.findById(refund.getOriginalFundingId()).orElseThrow(RefundService::notFound);
        return RefundResponse.from(refund, original.getReference(), clock.now());
    }

    private RefundResponse request(long actor, String reference, RefundRequest input, FundingType type) {
        long started = System.nanoTime();
        Long walletId = operations.findWalletIdByReference(reference).orElseThrow(RefundService::notFound);
        var wallet = wallets.findByIdWithLock(walletId).orElseThrow(RefundService::notFound);
        if (type == FundingType.DEPOSIT && !wallet.getUserId().equals(actor)) {
            throw notFound();
        }
        FundingOperation original = operations.findByWalletIdAndReference(walletId, reference)
                .orElseThrow(RefundService::notFound);
        if (original.isRefund() || original.getOperationType() != type
                || original.getStatus() != FundingStatus.COMPLETED
                || !GatewayProtocol.PROVIDER.equals(original.getProviderId())) {
            throw new FundingStateConflictException("Original payment is not eligible for this refund");
        }
        var replay = operations.findByOriginalFundingIdAndIdempotencyKey(original.getId(), input.idempotencyKey());
        var now = clock.now();
        if (replay.isPresent()) {
            if (replay.get().getAmount() != input.amount()) {
                throw new IdempotencyConflictException("Refund idempotency key already used with a different amount");
            }
            metrics.transition(FinancialMetrics.Kind.refund, FinancialMetrics.Transition.replayed);
            afterCompletion(LogEvent.refund, Operation.create_refund, Result.replay, started);
            return RefundResponse.from(replay.get(), reference, now);
        }
        if (!gateway.enabled() || !original.getMerchantAccount().equals(gateway.merchant())) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Refunds are unavailable");
        }
        if (!"ACTIVE".equals(wallet.getStatus())) {
            throw new InactiveWalletException("Wallet is not active");
        }
        if (!wallet.getCurrency().equals(original.getCurrency())) {
            throw new FundingStateConflictException("Wallet currency differs from the original payment");
        }
        if (operations.refundedOrPending(original.getId()).add(BigDecimal.valueOf(input.amount()))
                .compareTo(BigDecimal.valueOf(original.getAmount())) > 0) {
            throw new FundingStateConflictException("Refund exceeds the unsettled refundable amount");
        }

        if (type == FundingType.DEPOSIT) {
            if (wallet.getAvailableBalance() < input.amount()) {
                throw new InsufficientFundsException("Insufficient available funds for refund");
            }
            wallet.reserve(input.amount());
            wallet.setUpdatedAt(now);
        }
        var refund = FundingOperation.refund(original, input.amount(), input.idempotencyKey(), now,
                now.plus(timeouts.reservationTimeout()), now.plus(timeouts.processingTimeout()));
        operations.save(refund);
        audit.refundRequested(refund.getReference(), actor);
        metrics.transition(FinancialMetrics.Kind.refund, type == FundingType.DEPOSIT
                ? FinancialMetrics.Transition.reserved : FinancialMetrics.Transition.requested);
        afterCompletion(LogEvent.refund, Operation.create_refund, Result.committed, started);
        return RefundResponse.from(refund, reference, now);
    }

    private static ResourceNotFoundException notFound() {
        return new ResourceNotFoundException("Payment or refund not found");
    }
}
