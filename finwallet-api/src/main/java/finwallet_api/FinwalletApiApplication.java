package finwallet_api;

import finwallet_api.auth.ratelimit.RateLimitProperties;
import finwallet_api.funding.gateway.GatewaySettings;
import finwallet_api.funding.service.WithdrawalProperties;
import finwallet_api.transfer.risk.TransferPolicyProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties({TransferPolicyProperties.class, RateLimitProperties.class, WithdrawalProperties.class, GatewaySettings.class})
public class FinwalletApiApplication {

	public static void main(String[] args) {
		SpringApplication.run(FinwalletApiApplication.class, args);
	}

}
