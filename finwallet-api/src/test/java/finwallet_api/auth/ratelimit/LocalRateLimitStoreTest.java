package finwallet_api.auth.ratelimit;

import finwallet_api.auth.ratelimit.RateLimitProperties.Window;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class LocalRateLimitStoreTest {

    @Test
    void keepsExistingCountersWhenFullAndReclaimsExpiredEntries() {
        var clock = new AtomicLong(100);
        var store = new LocalRateLimitStore(1, clock::get);
        var window = new Window(1, 10);
        assertThat(store.hit("one", window)).isZero();
        assertThat(store.hit("two", window)).isPositive();
        assertThat(store.hit("one", window)).isEqualTo(10_000);
        clock.addAndGet(10_000);
        assertThat(store.hit("two", window)).isZero();
    }

    @Test
    void reservesSlotsAndSetsThrottleOnlyForFailures() {
        var clock = new AtomicLong(100);
        var store = new LocalRateLimitStore(2, clock::get);
        var window = new Window(1, 900);
        assertThat(store.reserve("account", "first", window)).isZero();
        assertThat(store.reserve("account", "pending", window)).isEqualTo(30_000);
        store.finish("account", "first", window, 10, false);
        assertThat(store.reserve("account", "second", window)).isZero();
        store.finish("account", "second", window, 10, true);
        assertThat(store.reserve("account", "third", window)).isEqualTo(10_000);
        clock.addAndGet(10_000);
        assertThat(store.reserve("account", "third", window)).isZero();
    }

    @Test
    void trustsOnlyNamedProxiesAndFallsBackForMalformedChains() {
        var window = new Window(1, 1);
        var policies = new RateLimitProperties("a".repeat(32), "test", "192.0.2.1,192.0.2.2",
                window, window, window, window, window, window, window, window, 900);
        var addresses = new ClientAddress(policies, "none");

        var spoofed = new MockHttpServletRequest();
        spoofed.setRemoteAddr("192.0.2.3");
        spoofed.addHeader("X-Forwarded-For", "192.0.2.4");
        assertThat(addresses.resolve(spoofed)).isEqualTo("192.0.2.3");

        var proxied = new MockHttpServletRequest();
        proxied.setRemoteAddr("192.0.2.1");
        proxied.addHeader("X-Forwarded-For", "192.0.2.4, 192.0.2.3, 192.0.2.2");
        assertThat(addresses.resolve(proxied)).isEqualTo("192.0.2.3");

        var malformed = new MockHttpServletRequest();
        malformed.setRemoteAddr("192.0.2.1");
        malformed.addHeader("X-Forwarded-For", "192.0.2.4, not-an-ip, 192.0.2.2");
        assertThat(addresses.resolve(malformed)).isEqualTo("192.0.2.1");
    }
}
