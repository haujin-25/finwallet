package finwallet_api.funding.service;

import finwallet_api.common.observability.FinancialMetrics;
import static finwallet_api.common.observability.OperationalLog.*;
import finwallet_api.audit.service.AuditService;
import finwallet_api.common.exception.CurrencyMismatchException;
import finwallet_api.common.exception.ResourceNotFoundException;
import finwallet_api.funding.dto.FundingResponse;
import finwallet_api.funding.entity.FundingOperation;
import finwallet_api.funding.entity.FundingStatus;
import finwallet_api.funding.entity.FundingType;
import finwallet_api.funding.entity.WithdrawalState;
import finwallet_api.funding.provider.PaymentProvider;
import finwallet_api.funding.provider.PaymentProvider.Confirmation;
import finwallet_api.funding.provider.PaymentProvider.Evidence;
import finwallet_api.funding.provider.PaymentProvider.Instruction;
import finwallet_api.funding.provider.PaymentProvider.Outcome;
import finwallet_api.funding.provider.PaymentProvider.Scenario;
import finwallet_api.funding.provider.PaymentProvider.Verification;
import finwallet_api.funding.provider.SimulatedPaymentProvider;
import finwallet_api.funding.repository.FundingJournalRepository;
import finwallet_api.funding.repository.FundingOperationRepository;
import finwallet_api.funding.repository.FundingProviderEventRepository;
import finwallet_api.funding.repository.FundingProviderEventRepository.Decision;
import finwallet_api.funding.repository.WithdrawalQueries;
import finwallet_api.wallet.entity.Wallet;
import finwallet_api.wallet.repository.WalletRepository;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class FundingSettlementService {

    private final FundingOperationRepository operations;
    private final WalletRepository wallets;
    private final FundingJournalRepository journal;
    private final Map<String, PaymentProvider> providers;
    private final FundingProviderEventRepository events;
    private final TransactionTemplate writeTransaction;
    private final WithdrawalQueries queries;
    private final WithdrawalProperties settings;
    private final AuditService audit;
    private final FinancialMetrics metrics;

    public FundingSettlementService(FundingOperationRepository operations, WalletRepository wallets,
                                    FundingJournalRepository journal, List<PaymentProvider> providers,
                                    WithdrawalQueries queries, WithdrawalProperties settings, AuditService audit,
                                    FundingProviderEventRepository events, PlatformTransactionManager transactions,
                                    FinancialMetrics metrics) {
        this.operations = operations;
        this.wallets = wallets;
        this.journal = journal;
        this.providers = providers.stream().collect(Collectors.toUnmodifiableMap(PaymentProvider::id, Function.identity()));
        this.queries = queries;
        this.settings = settings;
        this.audit = audit;
        this.metrics = metrics;
        this.events = events;
        this.writeTransaction = new TransactionTemplate(transactions);
        writeTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        writeTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Used only by trusted simulator callers, including the guarded development route. */
    @Transactional(propagation = Propagation.NEVER)
    public FundingResponse checkStatus(String reference, Scenario scenario) {
        return verifyAndSettle(reference, new SimulatedPaymentProvider.Simulation(Objects.requireNonNull(scenario)), true);
    }

    /** Accepts raw provider evidence. Only the registered adapter for the stored instruction can verify it. */
    @Transactional(propagation = Propagation.NEVER)
    public FundingResponse acceptEvidence(String reference, Evidence evidence) {
        return verifyAndSettle(reference, evidence, false);
    }

    private FundingResponse verifyAndSettle(String reference, Evidence evidence, boolean simulation) {
        long started = System.nanoTime();
        FundingOperation original = operations.findByReference(reference)
                .orElseThrow(() -> new ResourceNotFoundException("Funding operation not found"));
        Instruction instruction = instruction(original);
        PaymentProvider provider = providers.get(instruction.providerId());
        if (provider == null || simulation != SimulatedPaymentProvider.ID.equals(instruction.providerId())) {
            throw new FundingStateConflictException("Funding provider is unavailable for this operation");
        }

        metrics.verification(FinancialMetrics.ProviderResult.attempt);
        Confirmation confirmation;
        try {
            confirmation = provider.verify(instruction, evidence);
        } catch (RuntimeException failure) {
            metrics.verification(FinancialMetrics.ProviderResult.error);
            throw failure;
        }
        if (simulation && confirmation != null && confirmation.verification() == Verification.UNAVAILABLE) {
            metrics.verification(FinancialMetrics.ProviderResult.unavailable);
            FundingResponse response = writeTransaction.execute(status -> simulateTimeout(original, instruction));
            emit(Origin.backend, LogEvent.settlement, Operation.settle, Result.unresolved, started, null);
            return response;
        }
        if (!matches(instruction, confirmation)) {
            metrics.verification(FinancialMetrics.ProviderResult.rejected);
            emit(Origin.backend, LogEvent.provider_verification, Operation.verify, Result.rejected, started, null);
            throw new FundingStateConflictException("Provider evidence could not be verified against the instruction");
        }

        metrics.verification(FinancialMetrics.ProviderResult.verified);
        FundingResponse response;
        try {
            response = writeTransaction.execute(status -> applyConfirmation(original, instruction, confirmation, simulation));
        } catch (RuntimeException failure) {
            emit(Origin.backend, LogEvent.settlement, Operation.settle, Result.failed, started, null);
            throw failure;
        }
        if (response == null) {
            // Commit the verified conflict receipt before reporting the conflict.
            throw new FundingStateConflictException("Provider event conflicts with the funding operation");
        }
        emit(Origin.backend, LogEvent.settlement, Operation.settle, Result.completed, started, null);
        return response;
    }

    private FundingResponse applyConfirmation(FundingOperation original, Instruction instruction,
                                              Confirmation confirmation, boolean simulation) {
        Wallet wallet = lockWallet(original.getWalletId());
        FundingOperation operation = getOperation(wallet, original.getReference());
        OffsetDateTime now = queries.now();
        recheckInstruction(instruction, operation);
        if (confirmation.occurredAt().isAfter(now.toInstant().plusSeconds(300))
                || (!simulation && operation.getDispatchedAt() != null
                    && confirmation.occurredAt().isBefore(operation.getDispatchedAt().toInstant()))) {
            throw new FundingStateConflictException("Provider event time is out of range");
        }
        if (!operation.getCurrency().equals(wallet.getCurrency())) {
            throw new CurrencyMismatchException("Wallet currency differs from the funding operation");
        }

        boolean awaiting = operation.getWithdrawalState() == WithdrawalState.AWAITING_DISPATCH;
        if (simulation && awaiting && !canDispatch(wallet, operation, now)) {
            throw new FundingStateConflictException("Withdrawal cannot be dispatched");
        }
        FundingStatus target = switch (confirmation.outcome()) {
            case SUCCESS -> FundingStatus.COMPLETED;
            case DEFINITIVE_FAILURE -> FundingStatus.FAILED;
            case PROCESSING -> null;
        };
        boolean notDispatched = (awaiting && !simulation)
                || (operation.isRefund() && operation.getOperationType() == FundingType.DEPOSIT
                    && operation.getGatewayAttempts() == 0);
        Decision decision = decide(operation, target, notDispatched);
        var receipt = events.record(instruction.providerId(), operation.getReference(), confirmation, decision);
        if (receipt.decision() == Decision.CONFLICT) {
            metrics.receipt(FinancialMetrics.ProviderResult.conflict);
            return null;
        }
        if (!receipt.inserted()) metrics.receipt(FinancialMetrics.ProviderResult.duplicate);
        if (!receipt.inserted() || receipt.decision() == Decision.ACKNOWLEDGED) {
            return FundingResponse.from(operation);
        }

        if (operation.isRefund()) {
            recheckRefund(operation);
        }
        if (awaiting) {
            markDispatched(wallet, operation, now);
        }
        metrics.transition(FinancialMetrics.kind(operation), target == FundingStatus.COMPLETED
                        ? FinancialMetrics.Transition.settled : FinancialMetrics.Transition.definitive_failure,
                Duration.between(operation.getCreatedAt(), now));
        applyWalletEffect(wallet, operation, target, now);
        operation.resolve(target, confirmation.eventId(), now);
        if (target == FundingStatus.COMPLETED) {
            journal.append(operation);
        }
        if (operation.getOperationType() == FundingType.WITHDRAWAL) {
            audit.withdrawalSettled(operation.getReference(), target == FundingStatus.COMPLETED);
        }
        if (operation.isRefund()) {
            audit.refundSettled(operation.getReference(), target == FundingStatus.COMPLETED);
        }
        return FundingResponse.from(operation);
    }

    private void recheckRefund(FundingOperation refund) {
        var original = operations.findById(refund.getOriginalFundingId())
                .orElseThrow(() -> new FundingStateConflictException("Original payment is missing"));
        if (original.isRefund() || original.getStatus() != FundingStatus.COMPLETED
                || !original.getWalletId().equals(refund.getWalletId())
                || original.getOperationType() == refund.getOperationType()
                || !original.getCurrency().equals(refund.getCurrency())
                || !original.getMerchantAccount().equals(refund.getMerchantAccount())
                || !original.getProviderId().equals(refund.getProviderId())
                || !original.getProviderReference().equals(refund.getOriginalProviderReference())
                || operations.refundedOrPending(original.getId()).compareTo(BigDecimal.valueOf(original.getAmount())) > 0) {
            throw new FundingStateConflictException("Refund no longer matches the original payment");
        }
    }

    private static Decision decide(FundingOperation operation, FundingStatus target, boolean notDispatched) {
        if (notDispatched || operation.getWithdrawalState() == WithdrawalState.CANCELLED) {
            return Decision.CONFLICT;
        }
        if (target == null) {
            // Nonfinal evidence never releases a hold or reverses review or a terminal outcome.
            return Decision.ACKNOWLEDGED;
        }
        if (operation.getStatus() == FundingStatus.PENDING) {
            return Decision.APPLIED;
        }
        return operation.getStatus() == target ? Decision.ACKNOWLEDGED : Decision.CONFLICT;
    }

    private FundingResponse simulateTimeout(FundingOperation original, Instruction instruction) {
        Wallet wallet = lockWallet(original.getWalletId());
        FundingOperation operation = getOperation(wallet, original.getReference());
        recheckInstruction(instruction, operation);
        OffsetDateTime now = queries.now();
        if (operation.getWithdrawalState() == WithdrawalState.AWAITING_DISPATCH
                && !markDispatched(wallet, operation, now)) {
            throw new FundingStateConflictException("Withdrawal cannot be dispatched");
        }
        if (operation.getWithdrawalState() == WithdrawalState.PROCESSING) {
            requireReview(operation, now);
        }
        return FundingResponse.from(operation);
    }

    private static boolean matches(Instruction instruction, Confirmation event) {
        return event != null && event.verification() == Verification.VERIFIED
                && event.eventId() != null && !event.eventId().isBlank() && event.eventId().length() <= 100
                && event.eventId().indexOf(0) < 0
                && event.outcome() != null && event.occurredAt() != null
                && !event.occurredAt().isBefore(instruction.createdAt())
                && instruction.transactionReference().equals(event.transactionReference())
                && instruction.amount() == event.amount()
                && instruction.currency().equals(event.currency())
                && instruction.direction() == event.direction()
                && instruction.merchantAccount().equals(event.merchantAccount())
                && Objects.equals(instruction.originalTransactionReference(), event.originalTransactionReference());
    }

    private static void recheckInstruction(Instruction expected, FundingOperation operation) {
        if (!expected.equals(instruction(operation))) {
            throw new FundingStateConflictException("Funding instruction changed after provider verification");
        }
    }

    private static Instruction instruction(FundingOperation operation) {
        return new Instruction(operation.getProviderId(), operation.getProviderReference(), operation.getAmount(),
                operation.getCurrency(), operation.getOperationType(), operation.getMerchantAccount(),
                operation.getCreatedAt().toInstant(), operation.getOriginalProviderReference());
    }

    /**
     * Commit the point of no safe cancellation before dispatch. Only the first caller can claim it.
     * Invoke outside wallet-writing transactions.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED, propagation = Propagation.REQUIRES_NEW)
    public boolean claimForDispatch(String reference) {
        Wallet wallet = lockWallet(walletId(reference));
        var operation = getOperation(wallet, reference);
        boolean dispatched = markDispatched(wallet, operation, queries.now());
        if (dispatched) metrics.transition(FinancialMetrics.kind(operation), FinancialMetrics.Transition.dispatched);
        return dispatched;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, propagation = Propagation.REQUIRES_NEW)
    public FundingResponse cancel(long userId, String reference) {
        Wallet wallet = lockWallet(wallets.findIdByUserId(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Withdrawal not found")));
        FundingOperation operation = getOperation(wallet, reference);
        if (operation.getOperationType() != FundingType.WITHDRAWAL) {
            throw new ResourceNotFoundException("Withdrawal not found");
        }
        if (operation.getWithdrawalState() != WithdrawalState.CANCELLED) {
            if (operation.getWithdrawalState() != WithdrawalState.AWAITING_DISPATCH) {
                throw new FundingStateConflictException("Withdrawal can no longer be cancelled");
            }
            cancelReservation(wallet, operation, queries.now(), userId);
        }
        return FundingResponse.from(operation);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, propagation = Propagation.REQUIRES_NEW)
    public void expire(String reference) {
        var walletId = operations.findWalletIdByReference(reference);
        if (walletId.isEmpty()) {
            return;
        }
        var locked = wallets.tryLockById(walletId.get());
        if (locked.isEmpty()) {
            return;
        }
        Wallet wallet = locked.get();
        FundingOperation operation = getOperation(wallet, reference);
        OffsetDateTime now = queries.now();
        if (operation.getNextActionAt() == null || operation.getNextActionAt().isAfter(now)) {
            return;
        }
        if (operation.getWithdrawalState() == WithdrawalState.AWAITING_DISPATCH) {
            cancelReservation(wallet, operation, now, null);
        } else if (operation.getWithdrawalState() == WithdrawalState.PROCESSING) {
            requireReview(operation, now);
        }
    }

    private boolean markDispatched(Wallet wallet, FundingOperation operation, OffsetDateTime now) {
        if (!canDispatch(wallet, operation, now)) {
            return false;
        }
        operation.dispatch(now, now.plus(settings.processingTimeout()));
        audit.withdrawalDispatched(operation.getReference());
        return true;
    }

    private static boolean canDispatch(Wallet wallet, FundingOperation operation, OffsetDateTime now) {
        return operation.getWithdrawalState() == WithdrawalState.AWAITING_DISPATCH
                && "ACTIVE".equals(wallet.getStatus()) && operation.getNextActionAt().isAfter(now);
    }

    private void cancelReservation(Wallet wallet, FundingOperation operation, OffsetDateTime now, Long actorId) {
        wallet.release(operation.getAmount());
        wallet.setUpdatedAt(now);
        operation.cancel(now);
        metrics.transition(FinancialMetrics.kind(operation), actorId == null
                ? FinancialMetrics.Transition.expired : FinancialMetrics.Transition.cancelled);
        audit.withdrawalCancelled(operation.getReference(), actorId);
    }

    private void requireReview(FundingOperation operation, OffsetDateTime now) {
        operation.requireReview(now);
        metrics.transition(FinancialMetrics.kind(operation), FinancialMetrics.Transition.review_required);
        audit.withdrawalRequiresReview(operation.getReference());
    }

    private Long walletId(String reference) {
        return operations.findWalletIdByReference(reference)
                .orElseThrow(() -> new ResourceNotFoundException("Funding operation not found"));
    }

    private Wallet lockWallet(long walletId) {
        return wallets.findByIdWithLock(walletId)
                .orElseThrow(() -> new ResourceNotFoundException("Wallet not found"));
    }

    private FundingOperation getOperation(Wallet wallet, String reference) {
        return operations.findByWalletIdAndReference(wallet.getId(), reference)
                .orElseThrow(() -> new ResourceNotFoundException("Funding operation not found"));
    }

    private void applyWalletEffect(Wallet wallet, FundingOperation operation, FundingStatus target,
                                   OffsetDateTime now) {
        if (operation.getOperationType() == FundingType.WITHDRAWAL) {
            wallet.release(operation.getAmount());
            if (target == FundingStatus.COMPLETED) {
                wallet.setBalance(wallet.getBalance() - operation.getAmount());
            }
            wallet.setUpdatedAt(now);
        } else if (target == FundingStatus.COMPLETED) {
            wallet.setBalance(Math.addExact(wallet.getBalance(), operation.getAmount()));
            wallet.setUpdatedAt(now);
        }
    }
}
