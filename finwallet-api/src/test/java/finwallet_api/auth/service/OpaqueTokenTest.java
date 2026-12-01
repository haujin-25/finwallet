package finwallet_api.auth.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class OpaqueTokenTest {

    @Test
    void encodes256RandomBitsAndHashesThePresentedValue() throws Exception {
        String token = OpaqueToken.generate();
        assertThat(Base64.getUrlDecoder().decode(token)).hasSize(32);
        assertThat(OpaqueToken.generate()).isNotEqualTo(token);
        assertThat(OpaqueToken.hashIfValid(token)).containsExactly(
                MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void malformedCredentialsAreRejectedBeforeHashing() {
        assertThat(OpaqueToken.hashIfValid(null)).isNull();
        assertThat(OpaqueToken.hashIfValid("a".repeat(44))).isNull();
        assertThat(OpaqueToken.hashIfValid("=".repeat(43))).isNull();
    }
}
