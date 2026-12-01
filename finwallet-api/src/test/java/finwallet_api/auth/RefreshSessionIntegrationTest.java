package finwallet_api.auth;

import com.jayway.jsonpath.JsonPath;
import finwallet_api.auth.repository.RefreshSessionRepository;
import finwallet_api.common.security.JwtService;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class RefreshSessionIntegrationTest {

    private static final String COOKIE = "finwallet_refresh";
    private static final String CSRF = "X-FinWallet-CSRF";
    private static final String PASSWORD = "Refresh-Integration-Password";
    private static final String REFRESH = "/api/auth/refresh";
    private static final String LOGOUT = "/api/auth/logout";

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private JwtService jwt;
    @Autowired private PasswordEncoder passwords;
    @Autowired private RefreshSessionRepository sessions;

    private long userId;
    private String email;
    private final List<UUID> auditIds = new ArrayList<>();

    @BeforeEach
    void createAccount() {
        email = UUID.randomUUID() + "@refresh.finwallet.test";
        userId = jdbc.queryForObject("""
                INSERT INTO users (email, password_hash, full_name) VALUES (?, ?, 'Refresh Fixture')
                RETURNING id
                """, Long.class, email, passwords.encode(PASSWORD));
    }

    @AfterEach
    void cleanup() {
        jdbc.update("DELETE FROM audit_events WHERE actor_user_id = ?", userId);
        auditIds.forEach(id -> jdbc.update("DELETE FROM audit_events WHERE correlation_id = ?", id));
        jdbc.update("DELETE FROM users WHERE id = ?", userId);
    }

    @Test
    void loginReturnsLegacyJsonAndStoresOnlySha256InASevenDaySession() throws Exception {
        MvcResult result = login();
        String cookie = token(result);
        String accessToken = JsonPath.read(result.getResponse().getContentAsString(), "$.accessToken");
        var claims = jwt.extractAllClaims(accessToken);
        assertThat(Duration.between(claims.getIssuedAt().toInstant(), claims.getExpiration().toInstant()))
                .isEqualTo(Duration.ofMinutes(15));
        assertThat(result.getResponse().getContentAsString()).doesNotContain(cookie).doesNotContain("refreshToken");
        assertThat(result.getResponse().getHeader("Set-Cookie"))
                .contains("Path=/api/auth", "Secure", "HttpOnly", "SameSite=Strict", "Max-Age=")
                .doesNotContain("Domain=");
        assertThat(jdbc.queryForObject("""
                SELECT t.token_hash FROM refresh_tokens t JOIN refresh_sessions s ON s.id = t.session_id
                WHERE s.user_id = ?
                """, byte[].class, userId)).containsExactly(hash(cookie));
        assertThat(jdbc.queryForObject("""
                SELECT EXTRACT(EPOCH FROM expires_at - issued_at)::bigint FROM refresh_sessions WHERE user_id = ?
                """, Long.class, userId)).isEqualTo(604800);
    }

    @Test
    void rotatesAndThenReplayRevokesOnlyTheMatchingDevice() throws Exception {
        String first = token(login());
        String other = token(login());
        UUID family = family(first);
        OffsetDateTime expiry = jdbc.queryForObject(
                "SELECT expires_at FROM refresh_sessions WHERE id = ?", OffsetDateTime.class, family);

        MvcResult success = mvc.perform(cookieRequest(REFRESH, first))
                .andExpect(status().isOk()).andExpect(jsonPath("$.accessToken").isString())
                .andExpect(header().string("Cache-Control", "no-store")).andReturn();
        String rotated = token(success);
        assertThat(rotated).isNotEqualTo(first);
        assertThat(family(rotated)).isEqualTo(family);
        assertThat(jdbc.queryForObject("""
                SELECT expires_at FROM refresh_sessions WHERE id = ? AND last_rotated_at IS NOT NULL
                """, OffsetDateTime.class, family)).isEqualTo(expiry);
        assertThat(audit(success)).containsExactly("REFRESH", "SUCCESS", family.toString(), "{}");

        MvcResult replay = rejected(first);
        assertThat(audit(replay)).containsExactly("REFRESH_REUSE", "DENIED", family.toString(),
                "{\"reason\": \"TOKEN_REUSE\"}");
        assertThat(jdbc.queryForObject("SELECT revoked_at IS NOT NULL FROM refresh_sessions WHERE id = ?",
                Boolean.class, family)).isTrue();
        assertThat(audit(rejected(rotated))).containsExactly("REFRESH", "FAILURE", null,
                "{\"reason\": \"INVALID_REFRESH\"}");
        mvc.perform(cookieRequest(REFRESH, other)).andExpect(status().isOk());
    }

    @Test
    void concurrentRefreshHasOneWinnerAndCommitsReplayRevocation() throws Exception {
        String initial = token(login());
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                start.await();
                return mvc.perform(cookieRequest(REFRESH, initial)).andReturn();
            });
            var second = executor.submit(() -> {
                start.await();
                return mvc.perform(cookieRequest(REFRESH, initial)).andReturn();
            });
            start.countDown();
            var results = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
            assertThat(results).extracting(r -> r.getResponse().getStatus()).containsExactlyInAnyOrder(200, 401);
            for (MvcResult result : results) {
                if (result.getResponse().getStatus() == 200) {
                    rejected(token(result));
                } else {
                    assertThat(audit(result).getFirst()).isEqualTo("REFRESH_REUSE");
                }
            }
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE session_id = ?",
                Long.class, family(initial))).isEqualTo(2);
    }

    @Test
    void logoutClearsCookieOnceRevokesEvenWhileSuspendedAndLeavesOtherDevicesIntact() throws Exception {
        MvcResult login = login();
        String current = token(login);
        String other = token(login());
        String accessToken = JsonPath.read(login.getResponse().getContentAsString(), "$.accessToken");
        jdbc.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", userId);
        MvcResult logout = mvc.perform(cookieRequest(LOGOUT, current))
                .andExpect(status().isNoContent()).andExpect(header().string("Cache-Control", "no-store")).andReturn();
        assertThat(logout.getResponse().getHeader("Set-Cookie"))
                .contains(COOKIE + "=;", "Max-Age=0", "Path=/api/auth", "Secure", "HttpOnly", "SameSite=Strict");
        assertThat(audit(logout)).containsExactly("LOGOUT", "SUCCESS", family(current).toString(), "{}");
        MvcResult repeated = mvc.perform(cookieRequest(LOGOUT, current)).andExpect(status().isNoContent()).andReturn();
        assertThat(audit(repeated)).isEmpty();
        jdbc.update("UPDATE users SET status = 'ACTIVE' WHERE id = ?", userId);
        rejected(current);
        mvc.perform(cookieRequest(REFRESH, other)).andExpect(status().isOk());
        mvc.perform(get("/api/users/email/{email}", email).header("Authorization", "Bearer " + accessToken))
                .andExpect(status().isOk());
    }

    @Test
    void rejectsExpiredMissingAndInactiveCredentialsAndPurgesOnlyPastRetention() throws Exception {
        String expired = token(login());
        String inactive = token(login());
        jdbc.update("""
                UPDATE refresh_sessions SET issued_at = clock_timestamp() - INTERVAL '8 days',
                    expires_at = clock_timestamp() - INTERVAL '1 day' WHERE id = ?
                """, family(expired));
        rejected(expired);
        rejected(null);
        sessions.purgeExpiredBatch();
        assertThat(family(expired)).isNotNull();
        jdbc.update("""
                UPDATE refresh_sessions SET issued_at = clock_timestamp() - INTERVAL '15 days',
                    expires_at = clock_timestamp() - INTERVAL '8 days' WHERE id = ?
                """, family(expired));
        sessions.purgeExpiredBatch();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_tokens WHERE token_hash = ?", Long.class,
                hash(expired))).isZero();
        jdbc.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", userId);
        rejected(inactive);
        assertThat(jdbc.queryForObject("SELECT consumed_at IS NULL FROM refresh_tokens WHERE token_hash = ?",
                Boolean.class, hash(inactive))).isTrue();
    }

    @Test
    void cookieEndpointsRejectCsrfAndCrossOriginWithoutRevokingOrRotating() throws Exception {
        String current = token(login());
        for (String path : List.of(REFRESH, LOGOUT)) {
            MvcResult missing = mvc.perform(post(path).cookie(new Cookie(COOKIE, current)))
                    .andExpect(status().isForbidden()).andExpect(header().string("Cache-Control", "no-store"))
                    .andReturn();
            audit(missing);
            MvcResult foreign = mvc.perform(cookieRequest(path, current).header("Origin", "https://evil.test"))
                    .andExpect(status().isForbidden()).andExpect(header().doesNotExist("Access-Control-Allow-Origin"))
                    .andReturn();
            audit(foreign);
        }
        MvcResult preflight = mvc.perform(options(REFRESH).header("Origin", "https://evil.test")
                        .header("Access-Control-Request-Method", "POST").header("Access-Control-Request-Headers", CSRF))
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin")).andReturn();
        audit(preflight);
        mvc.perform(cookieRequest(REFRESH, current).header("Origin", "http://localhost"))
                .andExpect(status().isOk());
    }

    @Test
    void crossOriginLoginCannotReplaceTheBrowserSession() throws Exception {
        MvcResult denied = mvc.perform(loginRequest().header("Origin", "https://evil.test"))
                .andExpect(status().isForbidden()).andExpect(header().doesNotExist("Set-Cookie"))
                .andExpect(header().string("Cache-Control", "no-store")).andReturn();
        audit(denied);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_sessions WHERE user_id = ?",
                Long.class, userId)).isZero();
    }

    private MvcResult login() throws Exception {
        return mvc.perform(loginRequest())
                .andExpect(status().isOk()).andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(900))
                .andExpect(header().string("Cache-Control", "no-store")).andReturn();
    }

    private MockHttpServletRequestBuilder loginRequest() {
        return post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content("""
                {"email":"%s","password":"%s"}
                """.formatted(email, PASSWORD));
    }

    private MvcResult rejected(String token) throws Exception {
        MvcResult result = mvc.perform(cookieRequest(REFRESH, token)).andExpect(status().isUnauthorized()).andReturn();
        assertThat(result.getResponse().getContentAsString()).isEqualTo("Invalid refresh credentials");
        assertThat(result.getResponse().getHeader("Set-Cookie")).contains("Max-Age=0");
        auditIds.add(UUID.fromString(result.getResponse().getHeader("X-Request-ID")));
        return result;
    }

    private static MockHttpServletRequestBuilder cookieRequest(String path, String token) {
        var request = post(path).header(CSRF, "1");
        return token == null ? request : request.cookie(new Cookie(COOKIE, token));
    }

    private List<String> audit(MvcResult result) {
        UUID id = UUID.fromString(result.getResponse().getHeader("X-Request-ID"));
        auditIds.add(id);
        return jdbc.query("""
                SELECT event_type, outcome, resource_id, metadata::text FROM audit_events WHERE correlation_id = ?
                """, (row, index) -> java.util.Arrays.asList(
                row.getString(1), row.getString(2), row.getString(3), row.getString(4)), id)
                .stream().findFirst().orElse(List.of());
    }

    private UUID family(String token) throws Exception {
        return jdbc.queryForObject("SELECT session_id FROM refresh_tokens WHERE token_hash = ?", UUID.class, hash(token));
    }

    private static byte[] hash(String token) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
    }

    private static String token(MvcResult result) {
        return result.getResponse().getCookie(COOKIE).getValue();
    }
}
