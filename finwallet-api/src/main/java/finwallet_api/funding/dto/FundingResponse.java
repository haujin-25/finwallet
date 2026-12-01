package finwallet_api.funding.dto;

import finwallet_api.common.money.MinorUnitJson;
import tools.jackson.databind.annotation.JsonSerialize;

import com.fasterxml.jackson.annotation.JsonInclude;
import finwallet_api.funding.entity.FundingOperation;
import finwallet_api.funding.entity.WithdrawalState;
import finwallet_api.funding.entity.FundingStatus;
import finwallet_api.funding.entity.FundingType;
import java.time.OffsetDateTime;

public record FundingResponse(
        String reference,
        FundingType operationType,
        FundingStatus status,
        @JsonSerialize(using = MinorUnitJson.Serializer.class) long amount,
        String currency,
        String description,
        OffsetDateTime createdAt,
        OffsetDateTime resolvedAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) WithdrawalState withdrawalState,
        @JsonInclude(JsonInclude.Include.NON_NULL) OffsetDateTime reviewRequiredAt
) {
    public static FundingResponse from(FundingOperation operation) {
        return new FundingResponse(operation.getReference(), operation.getOperationType(), operation.getStatus(),
                operation.getAmount(), operation.getCurrency(), operation.getDescription(),
                operation.getCreatedAt(), operation.getResolvedAt(),
                operation.getWithdrawalState(), operation.getReviewRequiredAt());
    }
}
