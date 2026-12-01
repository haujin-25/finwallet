package finwallet_api.funding.gateway;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("finwallet.gateway")
public record GatewaySettings(boolean enabled, String baseUrl, String merchant, String apiSecret, String webhookSecret) {
    @Override
    public String toString() {
        return "GatewaySettings[enabled=" + enabled + "]";
    }
}
