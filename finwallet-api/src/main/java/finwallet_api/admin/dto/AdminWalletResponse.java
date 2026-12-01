package finwallet_api.admin.dto;

import finwallet_api.common.money.MinorUnitJson;
import finwallet_api.wallet.entity.Wallet;
import tools.jackson.databind.annotation.JsonSerialize;

public record AdminWalletResponse(
        long walletId,
        String currency,
        @JsonSerialize(using = MinorUnitJson.Serializer.class) long balance,
        @JsonSerialize(using = MinorUnitJson.Serializer.class) long reservedBalance,
        @JsonSerialize(using = MinorUnitJson.Serializer.class) long availableBalance,
        String status
) {

    public static AdminWalletResponse from(Wallet wallet) {
        return new AdminWalletResponse(wallet.getId(), wallet.getCurrency(), wallet.getBalance(),
                wallet.getReservedBalance(), wallet.getAvailableBalance(), wallet.getStatus());
    }
}
