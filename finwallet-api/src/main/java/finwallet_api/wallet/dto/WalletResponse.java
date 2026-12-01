package finwallet_api.wallet.dto;

import finwallet_api.common.money.MinorUnitJson;
import tools.jackson.databind.annotation.JsonSerialize;

public record WalletResponse(
        Long walletId,
        String currency,
        @JsonSerialize(using = MinorUnitJson.Serializer.class) Long balance,
        String status,
        @JsonSerialize(using = MinorUnitJson.Serializer.class) long reservedBalance,
        @JsonSerialize(using = MinorUnitJson.Serializer.class) long availableBalance
) {}
