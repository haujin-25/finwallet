package finwallet_api.transfer.dto;

import finwallet_api.common.money.MinorUnitJson;
import tools.jackson.databind.annotation.JsonSerialize;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.OffsetDateTime;

public record TransferHistoryItem(
        String transferReference,
        String direction,
        @JsonSerialize(using = MinorUnitJson.Serializer.class) Long amount,
        String currency,
        String status,
        String description,
        String counterpartyName,
        OffsetDateTime createdAt,
        String operationType,
        @JsonInclude(JsonInclude.Include.NON_NULL) String reversalOfReference
) {
}
