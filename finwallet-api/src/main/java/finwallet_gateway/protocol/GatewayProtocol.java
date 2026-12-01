package finwallet_gateway.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;

public final class GatewayProtocol {

    public static final String PROVIDER = "HTTP_SIMULATOR";
    public static final String TIMESTAMP = "X-FinWallet-Sent-At";
    public static final String SIGNATURE = "X-FinWallet-Signature";
    public static final int MAX_BODY = 8192;
    public static final JsonMapper JSON = JsonMapper.builder()
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private GatewayProtocol() {}

    public record Payment(String transactionReference, String instructionReference, long amount, String currency,
                          String direction, String merchantAccount, String idempotencyKey,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String originalTransactionReference) {
        public Payment(String transactionReference, String instructionReference, long amount, String currency,
                       String direction, String merchantAccount, String idempotencyKey) {
            this(transactionReference, instructionReference, amount, currency, direction, merchantAccount,
                    idempotencyKey, null);
        }
        public boolean validFor(String merchant) {
            return identifier(transactionReference, 80) && identifier(instructionReference, 50)
                    && identifier(idempotencyKey, 100) && amount > 0 && "MYR".equals(currency)
                    && ("DEPOSIT".equals(direction) || "WITHDRAWAL".equals(direction))
                    && merchant.equals(merchantAccount)
                    && (originalTransactionReference == null || identifier(originalTransactionReference, 80)
                        && !transactionReference.equals(originalTransactionReference));
        }
    }

    public record Acknowledgment(String transactionReference, String instructionReference) {}

    public record Event(String provider, String eventId, String instructionReference, String transactionReference,
                        long amount, String currency, String direction, String merchantAccount, String occurredAt,
                        String outcome, @JsonInclude(JsonInclude.Include.NON_NULL) String originalTransactionReference) {
        public Event(String provider, String eventId, String instructionReference, String transactionReference,
                     long amount, String currency, String direction, String merchantAccount, String occurredAt,
                     String outcome) {
            this(provider, eventId, instructionReference, transactionReference, amount, currency, direction,
                    merchantAccount, occurredAt, outcome, null);
        }
        public boolean valid() {
            return PROVIDER.equals(provider) && identifier(eventId, 100)
                    && identifier(instructionReference, 50) && identifier(transactionReference, 80)
                    && amount > 0 && currency != null && currency.matches("[A-Z]{3}")
                    && merchantAccount != null && !merchantAccount.isBlank() && merchantAccount.length() <= 100
                    && ("DEPOSIT".equals(direction) || "WITHDRAWAL".equals(direction))
                    && ("SUCCESS".equals(outcome) || "DEFINITIVE_FAILURE".equals(outcome) || "PROCESSING".equals(outcome))
                    && occurredAt != null
                    && (originalTransactionReference == null || identifier(originalTransactionReference, 80));
        }
    }

    public static String sign(String secret, String timestamp, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update(timestamp.getBytes(StandardCharsets.US_ASCII));
            mac.update((byte) '.');
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Cannot calculate gateway HMAC", failure);
        }
    }

    public static boolean verify(String secret, String timestamp, String signature, byte[] body, Instant now) {
        if (timestamp == null || !timestamp.matches("[0-9]{1,12}") || signature == null
                || !signature.matches("[0-9a-f]{64}") || body.length > MAX_BODY) {
            return false;
        }
        if (Math.abs(now.getEpochSecond() - Long.parseLong(timestamp)) > 300) {
            return false;
        }
        return equal(sign(secret, timestamp, body), signature);
    }

    public static boolean equal(String expected, String presented) {
        return presented != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                presented.getBytes(StandardCharsets.UTF_8));
    }

    public static void requireSecrets(String outbound, String webhook) {
        if (!strong(outbound) || !strong(webhook) || equal(outbound, webhook)) {
            throw new IllegalArgumentException("Gateway requires separate API and webhook secrets of at least 32 characters");
        }
    }

    public static URI requireLocalHttpOrHttps(String value) {
        URI uri = URI.create(value);
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                || uri.getRawQuery() != null
                || (!"https".equals(uri.getScheme()) && !("http".equals(uri.getScheme())
                    && Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost())))) {
            throw new IllegalArgumentException("Gateway URLs require HTTPS or loopback HTTP");
        }
        return uri;
    }

    public static boolean identifier(String value, int max) {
        return value != null && value.length() <= max && value.matches("[A-Za-z0-9._:-]+");
    }

    private static boolean strong(String secret) {
        return secret != null && secret.length() >= 32 && secret.matches("[!-~]+");
    }
}
