package finwallet_api.auth.controller;

import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.assertj.core.api.Assertions.assertThat;

class RefreshCookieTest {

    @Test
    void testModeOnlyRelaxesSecureOnLoopbackHttp() {
        var request = new MockHttpServletRequest();
        var cookies = new RefreshCookie(true);
        request.setServerName("localhost");
        request.setRemoteAddr("127.0.0.1");
        assertThat(cookies.issue(request, "sample", OffsetDateTime.now().plusMinutes(1)).isSecure()).isFalse();
        assertThat(cookies.clear(request).isSecure()).isFalse();
        request.setRemoteAddr("192.0.2.10");
        assertThat(cookies.clear(request).isSecure()).isTrue();
        request.setRemoteAddr("127.0.0.1");
        request.setServerName("finwallet.test");
        assertThat(cookies.clear(request).isSecure()).isTrue();
        request.setServerName("localhost");
        request.setSecure(true);
        assertThat(cookies.clear(request).isSecure()).isTrue();
    }
}
