package finwallet_api.common.observability;

import java.util.Set;

public final class ManagementAccess {
    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");
    private static final Set<String> MONITORING_LISTENERS = Set.of("172.30.196.2", "172.30.196.3");
    private static final String PROMETHEUS = "172.30.196.4";

    private ManagementAccess() {}

    public static void validate(String address, boolean tls) {
        if (!LOOPBACK.contains(address) && !(tls && MONITORING_LISTENERS.contains(address))) {
            throw new IllegalArgumentException("Management requires loopback or the dedicated TLS monitoring listener");
        }
    }

    public static boolean permits(String local, String remote, String path) {
        if (LOOPBACK.contains(local)) return LOOPBACK.contains(remote);
        if (!MONITORING_LISTENERS.contains(local)) return false;
        return local.equals(remote)
                || (PROMETHEUS.equals(remote) && ("/actuator/prometheus".equals(path) || "/metrics".equals(path)));
    }
}
