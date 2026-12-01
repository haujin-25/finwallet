package finwallet_api.funding.service;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("finwallet.withdrawal")
public record WithdrawalProperties(@DefaultValue("PT15M") Duration reservationTimeout,
                                   @DefaultValue("PT30M") Duration processingTimeout,
                                   @DefaultValue("100") int batchSize) {

    public WithdrawalProperties {
        validateTimeout(reservationTimeout);
        validateTimeout(processingTimeout);
        if (batchSize < 1 || batchSize > 1000) {
            throw new IllegalArgumentException("Withdrawal sweep batch size must be between 1 and 1000");
        }
    }

    private static void validateTimeout(Duration value) {
        if (value.compareTo(Duration.ofSeconds(1)) < 0 || value.compareTo(Duration.ofDays(30)) > 0) {
            throw new IllegalArgumentException("Withdrawal timeout must be between one second and 30 days");
        }
    }
}
