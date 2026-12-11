package finwallet_api.funding.service;

import finwallet_api.common.observability.FinancialMetrics;
import static finwallet_api.common.observability.OperationalLog.*;

import finwallet_api.common.exception.CurrencyMismatchException;
import finwallet_api.common.exception.IdempotencyConflictException;
import finwallet_api.common.exception.InactiveWalletException;
import finwallet_api.common.exception.InsufficientFundsException;
import finwallet_api.common.exception.ResourceNotFoundException;
import finwallet_api.funding.dev.DevFundingEnabled;
import finwallet_api.funding.dto.FundingRequest;
import finwallet_api.funding.dto.FundingResponse;
import finwallet_api.funding.entity.FundingOperation;
import finwallet_api.funding.entity.FundingType;
import finwallet_api.funding.gateway.GatewaySettings;
import finwallet_gateway.protocol.GatewayProtocol;
import finwallet_api.funding.repository.FundingOperationRepository;
import finwallet_api.funding.repository.WithdrawalQueries;
import finwallet_api.wallet.entity.Wallet;
import finwallet_api.wallet.repository.WalletRepository;
import java.time.OffsetDateTime;
import java.util.Objects;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FundingService {

    private final FundingOperationRepository operations;
    private final WalletRepository wallets;

    private final WithdrawalQueries queries;
    private final WithdrawalProperties withdrawals;
    private final Environment environment;
    private final GatewaySettings gateway;
    private final FinancialMetrics metrics;

    public FundingService(FundingOperationRepository operations, WalletRepository wallets,
                          WithdrawalQueries queries, WithdrawalProperties withdrawals, Environment environment,
                          GatewaySettings gateway, FinancialMetrics metrics) {
        this.operations = operations;
        this.wallets = wallets;
        this.queries = queries;
        this.withdrawals = withdrawals;
        this.environment = environment;
        this.gateway = gateway;
        this.metrics = metrics;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public FundingResponse request(Long userId, FundingType type, FundingRequest request) {
        long started = System.nanoTime();
        Long walletId = walletId(userId);
        Wallet wallet = wallets.findByIdWithLock(walletId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found"));

        var existing = operations.findByWalletIdAndOperationTypeAndIdempotencyKeyAndOriginalFundingIdIsNull(
                walletId, type, request.idempotencyKey());
        if (existing.isPresent()) {
            FundingOperation original = existing.get();
            if (original.getAmount() != request.amount()
                    || !Objects.equals(original.getDescription(), request.description())) {
                throw new IdempotencyConflictException("Idempotency key already used for a different funding request");
            }
            metrics.transition(FinancialMetrics.kind(original), FinancialMetrics.Transition.replayed);
            afterCompletion(LogEvent.funding, Operation.create_funding, Result.replay, started);
            return FundingResponse.from(original);
        }

        if (!"ACTIVE".equals(wallet.getStatus())) {
            throw new InactiveWalletException("Wallet is not active");
        }
        if (!FundingOperation.CURRENCY.equals(wallet.getCurrency())) {
            throw new CurrencyMismatchException("Funding requires a MYR wallet");
        }

        if (type == FundingType.WITHDRAWAL && !gateway.enabled() && !DevFundingEnabled.settlementAvailable(environment)) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Withdrawals are unavailable");
        }
        OffsetDateTime now = queries.now();
        OffsetDateTime deadline = now.plus(withdrawals.reservationTimeout());
        FundingOperation operation = gateway.enabled()
                ? new FundingOperation(walletId, type, request.amount(), request.description(), request.idempotencyKey(),
                    now, deadline, GatewayProtocol.PROVIDER, gateway.merchant(), "GWS:")
                : new FundingOperation(walletId, type, request.amount(), request.description(), request.idempotencyKey(),
                    now, deadline);
        if (type == FundingType.WITHDRAWAL) {
            if (wallet.getAvailableBalance() < request.amount()) {
                throw new InsufficientFundsException("Insufficient available funds");
            }
            wallet.reserve(request.amount());
            wallet.setUpdatedAt(now);
        }
        metrics.transition(FinancialMetrics.kind(operation), type == FundingType.WITHDRAWAL
                ? FinancialMetrics.Transition.reserved : FinancialMetrics.Transition.requested);
        afterCompletion(LogEvent.funding, Operation.create_funding, Result.committed, started);
        return FundingResponse.from(operations.save(operation));
    }

    @Transactional(readOnly = true)
    public FundingResponse get(Long userId, String reference) {
        return operations.findByWalletIdAndReference(walletId(userId), reference)
                .map(FundingResponse::from)
                .orElseThrow(() -> new ResourceNotFoundException("Funding operation not found"));
    }

    private Long walletId(Long userId) {
        return wallets.findIdByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found"));
    }
}
