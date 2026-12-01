package finwallet_api.common.money;

import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;

import java.util.regex.Pattern;

/** Exact public monetary wire format. Storage and financial arithmetic remain signed 64-bit. */
public final class MinorUnitJson {

    public static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private static final Pattern DECIMAL = Pattern.compile("[1-9][0-9]{15,18}");

    private MinorUnitJson() {}

    public static Long readAmount(JsonNode node, DeserializationContext context) {
        if (node.isMissingNode() || node.isNull()) return null;
        if (node.isIntegralNumber() && node.canConvertToLong()) {
            long amount = node.asLong();
            if (amount >= -MAX_SAFE_INTEGER && amount <= MAX_SAFE_INTEGER) return amount;
        } else if (node.isString() && DECIMAL.matcher(node.asString()).matches()) {
            try {
                long amount = Long.parseLong(node.asString());
                if (amount > MAX_SAFE_INTEGER) return amount;
            } catch (NumberFormatException ignored) {
                // The decimal exceeds the signed 64-bit range.
            }
        }
        return context.reportInputMismatch(Long.class,
                "Expected integer sen as a safe JSON number or an exact decimal string above the safe range");
    }

    public static final class Serializer extends ValueSerializer<Long> {
        @Override
        public void serialize(Long amount, JsonGenerator generator, SerializationContext context) {
            if (amount >= -MAX_SAFE_INTEGER && amount <= MAX_SAFE_INTEGER) {
                generator.writeNumber(amount);
            } else {
                generator.writeString(Long.toString(amount));
            }
        }
    }
}
