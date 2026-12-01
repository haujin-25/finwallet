package finwallet_api.funding.entity;

import finwallet_api.funding.provider.SimulatedPaymentProvider;
import jakarta.persistence.*;
import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "funding_operations")
public class FundingOperation {

    public static final String CURRENCY = "MYR";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 50, updatable = false)
    private String reference;

    @Column(name = "wallet_id", nullable = false, updatable = false)
    private Long walletId;

    @Enumerated(EnumType.STRING)
    @Column(name = "operation_type", nullable = false, length = 12, updatable = false)
    private FundingType operationType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 12)
    private FundingStatus status;

    @Column(nullable = false, updatable = false)
    private long amount;

    @Column(nullable = false, length = 3, updatable = false)
    private String currency;

    @Column(length = 500, updatable = false)
    private String description;

    @Column(name = "idempotency_key", nullable = false, length = 255, updatable = false)
    private String idempotencyKey;

    @Column(name = "provider_reference", nullable = false, length = 80, updatable = false)
    private String providerReference;

    @Column(name = "provider_id", nullable = false, length = 40, updatable = false)
    private String providerId;

    @Column(name = "merchant_account", nullable = false, length = 100, updatable = false)
    private String merchantAccount;

    @Column(name = "provider_event_reference", length = 100)
    private String providerEventReference;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @Column(name = "resolved_at")
    private OffsetDateTime resolvedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "withdrawal_state", length = 20)
    private WithdrawalState withdrawalState;

    @Column(name = "next_action_at")
    private OffsetDateTime nextActionAt;

    @Column(name = "dispatched_at")
    private OffsetDateTime dispatchedAt;

    @Column(name = "review_required_at")
    private OffsetDateTime reviewRequiredAt;

    @Column(name = "original_funding_id", updatable = false)
    private Long originalFundingId;

    @Column(name = "original_provider_reference", updatable = false, length = 80)
    private String originalProviderReference;

    @Column(name = "refund_due_at", updatable = false)
    private OffsetDateTime refundDueAt;

    @Column(name = "gateway_attempts", insertable = false, updatable = false)
    private int gatewayAttempts;

    protected FundingOperation() {
    }

    public FundingOperation(Long walletId, FundingType type, long amount, String description,
                            String idempotencyKey, OffsetDateTime createdAt, OffsetDateTime dispatchDeadline) {
        this(walletId, type, amount, description, idempotencyKey, createdAt, dispatchDeadline,
                SimulatedPaymentProvider.ID, SimulatedPaymentProvider.MERCHANT, "SIM:");
    }

    public FundingOperation(Long walletId, FundingType type, long amount, String description, String idempotencyKey,
                            OffsetDateTime createdAt, OffsetDateTime dispatchDeadline,
                            String providerId, String merchantAccount, String providerPrefix) {
        if (amount <= 0) {
            throw new IllegalArgumentException("Amount must be positive");
        }
        this.walletId = Objects.requireNonNull(walletId);
        this.operationType = Objects.requireNonNull(type);
        this.reference = (type == FundingType.DEPOSIT ? "DEP-" : "WDR-") + UUID.randomUUID();
        this.providerReference = providerPrefix + reference;
        this.providerId = Objects.requireNonNull(providerId);
        this.merchantAccount = Objects.requireNonNull(merchantAccount);
        this.status = FundingStatus.PENDING;
        this.amount = amount;
        this.currency = CURRENCY;
        this.description = description;
        this.idempotencyKey = Objects.requireNonNull(idempotencyKey);
        this.createdAt = Objects.requireNonNull(createdAt);
        if (type == FundingType.WITHDRAWAL) {
            this.withdrawalState = WithdrawalState.AWAITING_DISPATCH;
            this.nextActionAt = Objects.requireNonNull(dispatchDeadline);
        }
    }

    public static FundingOperation refund(FundingOperation original, long amount, String key, OffsetDateTime now,
                                          OffsetDateTime dispatchDeadline, OffsetDateTime creditDeadline) {
        FundingType movement = original.operationType == FundingType.DEPOSIT ? FundingType.WITHDRAWAL : FundingType.DEPOSIT;
        var refund = new FundingOperation(original.walletId, movement, amount, null, key, now, dispatchDeadline,
                original.providerId, original.merchantAccount, "GWS:");
        refund.reference = "RFD-" + UUID.randomUUID();
        refund.providerReference = "GWS:" + refund.reference;
        refund.originalFundingId = original.id;
        refund.originalProviderReference = original.providerReference;
        refund.refundDueAt = movement == FundingType.DEPOSIT ? creditDeadline : null;
        return refund;
    }

    public boolean isRefund() { return originalFundingId != null; }
    public Long getOriginalFundingId() { return originalFundingId; }
    public String getOriginalProviderReference() { return originalProviderReference; }
    public OffsetDateTime getRefundDueAt() { return refundDueAt; }
    public int getGatewayAttempts() { return gatewayAttempts; }

    public void dispatch(OffsetDateTime now, OffsetDateTime processingDeadline) {
        requireWithdrawalState(WithdrawalState.AWAITING_DISPATCH);
        withdrawalState = WithdrawalState.PROCESSING;
        dispatchedAt = now;
        nextActionAt = processingDeadline;
    }

    public void requireReview(OffsetDateTime now) {
        requireWithdrawalState(WithdrawalState.PROCESSING);
        withdrawalState = WithdrawalState.UNKNOWN;
        reviewRequiredAt = now;
        nextActionAt = null;
    }

    public void cancel(OffsetDateTime now) {
        requireWithdrawalState(WithdrawalState.AWAITING_DISPATCH);
        status = FundingStatus.FAILED;
        withdrawalState = WithdrawalState.CANCELLED;
        resolvedAt = now;
        nextActionAt = null;
    }

    private void requireWithdrawalState(WithdrawalState expected) {
        if (status != FundingStatus.PENDING || withdrawalState != expected) {
            throw new IllegalStateException("Invalid withdrawal transition");
        }
    }

    public void resolve(FundingStatus outcome, String eventReference, OffsetDateTime resolvedAt) {
        if (status != FundingStatus.PENDING || (outcome != FundingStatus.COMPLETED && outcome != FundingStatus.FAILED)) {
            throw new IllegalStateException("Invalid funding status transition");
        }
        if (operationType == FundingType.WITHDRAWAL
                && withdrawalState != WithdrawalState.PROCESSING && withdrawalState != WithdrawalState.UNKNOWN) {
            throw new IllegalStateException("Withdrawal must be dispatched before settlement");
        }
        withdrawalState = null;
        nextActionAt = null;
        this.providerEventReference = Objects.requireNonNull(eventReference);
        this.resolvedAt = Objects.requireNonNull(resolvedAt);
        this.status = outcome;
    }

    public Long getId() { return id; }
    public String getReference() { return reference; }
    public Long getWalletId() { return walletId; }
    public FundingType getOperationType() { return operationType; }
    public FundingStatus getStatus() { return status; }
    public long getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public String getDescription() { return description; }
    public String getProviderId() { return providerId; }
    public String getMerchantAccount() { return merchantAccount; }
    public String getProviderReference() { return providerReference; }
    public String getProviderEventReference() { return providerEventReference; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public WithdrawalState getWithdrawalState() { return withdrawalState; }
    public OffsetDateTime getNextActionAt() { return nextActionAt; }
    public OffsetDateTime getDispatchedAt() { return dispatchedAt; }
    public OffsetDateTime getReviewRequiredAt() { return reviewRequiredAt; }
    public OffsetDateTime getResolvedAt() { return resolvedAt; }
}
