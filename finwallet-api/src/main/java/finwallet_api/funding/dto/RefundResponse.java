package finwallet_api.funding.dto;

import finwallet_api.common.money.MinorUnitJson;
import tools.jackson.databind.annotation.JsonSerialize;

import finwallet_api.funding.entity.FundingOperation;
import finwallet_api.funding.entity.FundingType;
import finwallet_api.funding.entity.WithdrawalState;
import java.time.OffsetDateTime;

public record RefundResponse(String reference, String originalReference, Kind kind, State status, @JsonSerialize(using = MinorUnitJson.Serializer.class) long amount,
                             String currency, OffsetDateTime createdAt, OffsetDateTime resolvedAt) {

    public enum Kind { DEPOSIT_REFUND, PAYOUT_RETURN }
    public enum State { REQUESTED, PROCESSING, COMPLETED, FAILED, UNKNOWN }

    public static RefundResponse from(FundingOperation refund, String originalReference, OffsetDateTime now) {
        Kind kind = refund.getOperationType() == FundingType.WITHDRAWAL ? Kind.DEPOSIT_REFUND : Kind.PAYOUT_RETURN;
        State state = switch (refund.getStatus()) {
            case COMPLETED -> State.COMPLETED;
            case FAILED -> State.FAILED;
            case PENDING -> {
                if (refund.getWithdrawalState() == WithdrawalState.UNKNOWN
                        || (refund.getRefundDueAt() != null && !refund.getRefundDueAt().isAfter(now))) {
                    yield State.UNKNOWN;
                }
                if (refund.getWithdrawalState() == WithdrawalState.PROCESSING || refund.getGatewayAttempts() > 0) {
                    yield State.PROCESSING;
                }
                yield State.REQUESTED;
            }
        };
        return new RefundResponse(refund.getReference(), originalReference, kind, state, refund.getAmount(),
                refund.getCurrency(), refund.getCreatedAt(), refund.getResolvedAt());
    }
}
