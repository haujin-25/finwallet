package finwallet_api.funding.dto;

import finwallet_api.common.money.MinorUnitJson;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

@JsonDeserialize(using = RefundRequest.Deserializer.class)
public record RefundRequest(@NotNull @Positive Long amount,
                            @NotBlank @Size(max = 255) @Pattern(regexp = "[A-Za-z0-9._:-]+") String idempotencyKey) {
    static final class Deserializer extends ValueDeserializer<RefundRequest> {
        @Override
        public RefundRequest deserialize(JsonParser parser, DeserializationContext context) {
            JsonNode body = context.readTree(parser);
            if (!body.isObject() || body.propertyNames().stream()
                    .anyMatch(field -> !field.equals("amount") && !field.equals("idempotencyKey"))) {
                return context.reportInputMismatch(this, "Invalid refund request fields");
            }
            Long amount = MinorUnitJson.readAmount(body.path("amount"), context);
            JsonNode key = body.path("idempotencyKey");
            if (!key.isMissingNode() && !key.isNull() && !key.isString()) {
                return context.reportInputMismatch(this, "Refund amount must be integer sen and idempotency key must be text");
            }
            return new RefundRequest(amount,
                    key.isString() ? key.asString() : null);
        }
    }
}
