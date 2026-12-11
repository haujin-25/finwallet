package finwallet_api.common.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ManagementAccessTest {
    @Test
    void restrictsManagementToLoopbackOrAnAuthenticatedScrapeNetwork() {
        for (String address : new String[]{"0.0.0.0", "10.1.2.3", "172.30.196.4"}) {
            assertThatThrownBy(() -> ManagementAccess.validate(address, true))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> ManagementAccess.validate("172.30.196.2", false))
                .isInstanceOf(IllegalArgumentException.class);
        ManagementAccess.validate("172.30.196.2", true);
        ManagementAccess.validate("127.0.0.1", false);
        assertThat(ManagementAccess.permits("172.30.196.2", "172.30.196.4", "/actuator/prometheus")).isTrue();
        assertThat(ManagementAccess.permits("172.30.196.3", "172.30.196.4", "/metrics")).isTrue();
        assertThat(ManagementAccess.permits("172.30.196.2", "172.30.196.4", "/actuator/health")).isFalse();
        assertThat(ManagementAccess.permits("172.30.196.2", "172.30.196.3", "/actuator/prometheus")).isFalse();
        assertThat(ManagementAccess.permits("127.0.0.1", "172.30.196.4", "/actuator/prometheus")).isFalse();
        assertThat(ManagementAccess.permits("127.0.0.1", "127.0.0.1", "/actuator/health")).isTrue();
    }

    @Test
    void boundsDedicatedCredentialFileAndRejectsAmbiguousSources(@TempDir Path dir) throws Exception {
        Path secret = dir.resolve("fixture");
        String credential = "synthetic".repeat(4);
        Files.writeString(secret, credential + "\n");
        var token = ManagementToken.load("", secret.toString());
        assertThat(token.accepts("Bearer " + credential)).isTrue();
        assertThat(token.accepts(null)).isFalse();
        assertThatThrownBy(() -> ManagementToken.load(credential, secret.toString()))
                .isInstanceOf(IllegalArgumentException.class);
        Files.writeString(secret, "a".repeat(131));
        assertThatThrownBy(() -> ManagementToken.load("", secret.toString()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
