package finwallet_api.wallet.dto;

import finwallet_api.common.money.MinorUnitJson;
import tools.jackson.databind.annotation.JsonSerialize;

import java.time.OffsetDateTime;
import java.util.List;

public record WalletActivityPage(List<Item> items, int page, int size, boolean hasNext) {

    public enum Type {
        DEPOSIT("DEPOSIT", null), WITHDRAWAL("WITHDRAWAL", null), REVERSAL("REVERSAL", null),
        REFUND("REFUND", null), TRANSFER_IN("TRANSFER", "INCOMING"), TRANSFER_OUT("TRANSFER", "OUTGOING");

        public final String operation;
        public final String direction;

        Type(String operation, String direction) {
            this.operation = operation;
            this.direction = direction;
        }
    }

    public record Item(String reference, String operationType, String direction, @JsonSerialize(using = MinorUnitJson.Serializer.class) long amount, String currency,
                       String status, String description, OffsetDateTime createdAt) {
    }
}
