package finwallet_api.transfer.dto;

import finwallet_api.common.money.MinorUnitJson;
import tools.jackson.databind.annotation.JsonSerialize;

import java.time.OffsetDateTime;

public record TransferResponse(
        String transferReference,
        Long senderWalletId,
        Long recipientWalletId,
        @JsonSerialize(using = MinorUnitJson.Serializer.class) Long amount,
        String currency,
        String status,
        String description,
        OffsetDateTime createdAt
) {
}
