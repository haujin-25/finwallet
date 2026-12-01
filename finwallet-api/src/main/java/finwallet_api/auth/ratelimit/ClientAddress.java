package finwallet_api.auth.ratelimit;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
final class ClientAddress {

    private final Set<String> proxies;

    ClientAddress(RateLimitProperties properties,
                  @Value("${server.forward-headers-strategy:none}") String forwardingStrategy) {
        if (!"none".equalsIgnoreCase(forwardingStrategy)) {
            throw new IllegalArgumentException("Rate limiting requires server.forward-headers-strategy=none");
        }
        proxies = Arrays.stream(properties.trustedProxies().split(",", -1))
                .map(String::strip)
                .filter(value -> !value.isEmpty())
                .map(value -> {
                    String ip = literal(value);
                    if (ip == null) {
                        throw new IllegalArgumentException("Trusted proxies must be literal IP addresses");
                    }
                    return ip;
                })
                .collect(Collectors.toUnmodifiableSet());
    }

    String resolve(HttpServletRequest request) {
        String peer = literal(request.getRemoteAddr());
        if (peer == null) {
            return "unknown";
        }
        if (!proxies.contains(peer)) {
            return peer;
        }
        var headers = request.getHeaders("X-Forwarded-For");
        if (!headers.hasMoreElements()) {
            return peer;
        }
        String chain = headers.nextElement();
        if (headers.hasMoreElements() || chain.length() > 2048) {
            return peer;
        }
        String[] hops = chain.split(",", -1);
        if (hops.length > 16) {
            return peer;
        }
        // Only addresses to the right of the first untrusted hop were supplied by our proxies.
        for (int i = hops.length - 1; i >= 0; i--) {
            String address = literal(hops[i].strip());
            if (address == null) {
                return peer;
            }
            if (!proxies.contains(address)) {
                return address;
            }
        }
        return peer;
    }

    private static String literal(String value) {
        if (value == null || value.length() > 45) {
            return null;
        }
        if (!value.contains(":")) {
            String[] octets = value.split("\\.", -1);
            if (octets.length != 4) {
                return null;
            }
            for (String octet : octets) {
                if (!octet.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(octet) > 255) {
                    return null;
                }
            }
            return value;
        }
        if (!value.matches("[0-9a-fA-F:.]+")) {
            return null;
        }
        try {
            return InetAddress.getByName(value).getHostAddress();
        } catch (UnknownHostException invalid) {
            return null;
        }
    }
}
