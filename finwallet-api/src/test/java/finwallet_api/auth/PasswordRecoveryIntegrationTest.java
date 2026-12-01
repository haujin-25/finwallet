package finwallet_api.auth;

import com.icegreen.greenmail.util.GreenMail;
import com.jayway.jsonpath.JsonPath;
import com.icegreen.greenmail.util.ServerSetup;
import finwallet_api.auth.repository.PasswordResetRepository;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "finwallet.deployment-mode=local",
        "server.address=127.0.0.1",
        "finwallet.dev.funding.enabled=true",
        "finwallet.dev.funding.token=integration-test-dev-funding-token",
        "finwallet.auth.rate-limit.forgot-account.limit=4",
        "finwallet.auth.rate-limit.forgot-ip.limit=4",
        "finwallet.auth.rate-limit.reset-ip.limit=6"
})
@org.springframework.test.context.ActiveProfiles("test")
@AutoConfigureMockMvc
class PasswordRecoveryIntegrationTest {

    private static final String FORGOT = "/api/auth/forgot-password";
    private static final String RESET = "/api/auth/reset-password";
    private static final String ORIGINAL = "Original-Recovery-Password";
    private static final String REPLACEMENT = "Replacement-Recovery-Password";
    private static final String COOKIE = "finwallet_refresh";
    private static final String FRONTEND = "https://wallet.example.test:8443";
    private static final Pattern MAIL_TOKEN = Pattern.compile(Pattern.quote(FRONTEND) + "/reset-password#token=([A-Za-z0-9_-]{43})");
    private static final AtomicInteger NEXT_IP = new AtomicInteger();
    private static final GreenMail SMTP = new GreenMail(new ServerSetup(0, "127.0.0.1", ServerSetup.PROTOCOL_SMTP));

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PasswordEncoder passwords;
    @Autowired private PasswordResetRepository resets;
    @Autowired @Qualifier("passwordRecoveryExecutor") private ThreadPoolTaskExecutor worker;

    private final List<UUID> correlations = new ArrayList<>();
    private String email;
    private long userId;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) {
        SMTP.start();
        properties.add("spring.mail.host", () -> "127.0.0.1");
        properties.add("spring.mail.port", () -> SMTP.getSmtp().getPort());
        properties.add("spring.mail.properties.mail.smtp.auth", () -> false);
        properties.add("spring.mail.properties.mail.smtp.starttls.enable", () -> false);
        properties.add("spring.mail.properties.mail.smtp.starttls.required", () -> false);
        properties.add("finwallet.auth.recovery.frontend-origin", () -> FRONTEND);
        String namespace = "rp-" + UUID.randomUUID();
        properties.add("finwallet.auth.rate-limit.namespace", () -> namespace);
    }

    @AfterAll
    static void stopSmtp() {
        SMTP.stop();
    }

    @BeforeEach
    void createFixture() throws Exception {
        SMTP.purgeEmailFromAllMailboxes();
        email = UUID.randomUUID() + "@recovery.finwallet.test";
        userId = jdbc.queryForObject("""
                INSERT INTO users (email, password_hash, full_name) VALUES (?, ?, 'Recovery Fixture') RETURNING id
                """, Long.class, email, passwords.encode(ORIGINAL));
        jdbc.update("INSERT INTO wallets (user_id, balance) VALUES (?, 2300)", userId);
    }

    @AfterEach
    void cleanFixture() throws Exception {
        awaitWorker();
        correlations.forEach(id -> jdbc.update("DELETE FROM audit_events WHERE correlation_id = ?", id));
        jdbc.update("DELETE FROM audit_events WHERE actor_user_id = ?", userId);
        jdbc.update("DELETE FROM funding_operations WHERE wallet_id = (SELECT id FROM wallets WHERE user_id = ?)", userId);
        jdbc.update("DELETE FROM wallets WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM users WHERE id = ?", userId);
    }

    @Test
    void existingUnknownAndSuspendedReturnSameResponseAndOnlyActiveReceivesMail() throws Exception {
        MvcResult unknown = forgot(UUID.randomUUID() + "@recovery.finwallet.test", nextIp());
        MvcResult known = forgot(email.toUpperCase(Locale.ROOT), nextIp());
        String token = mailToken(1);
        jdbc.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", userId);
        MvcResult suspended = forgot(email, nextIp());
        awaitWorker();

        String response = known.getResponse().getContentAsString();
        assertThat(response).isEqualTo(unknown.getResponse().getContentAsString())
                .isEqualTo(suspended.getResponse().getContentAsString()).doesNotContain(token, email);
        assertThat(SMTP.getReceivedMessages()).hasSize(1);
        assertThat(SMTP.getReceivedMessages()[0].getAllRecipients()[0].toString()).isEqualTo(email);
        assertThat(jdbc.queryForObject("SELECT token_hash FROM password_reset_tokens WHERE user_id = ?",
                byte[].class, userId)).containsExactly(hash(token));
        assertThat(jdbc.queryForObject("""
                SELECT EXTRACT(EPOCH FROM expires_at - created_at)::bigint FROM password_reset_tokens WHERE user_id = ?
                """, Long.class, userId)).isEqualTo(900);
        for (MvcResult request : List.of(unknown, known, suspended)) {
            assertThat(audit(request)).containsExactly("PASSWORD_RESET_REQUESTED:SUCCESS:{}");
        }
        rejected(token);
    }

    @Test
    void resetReplacesBcryptPasswordRevokesEveryDeviceAndInvalidatesOtherLinks() throws Exception {
        MvcResult before = login(ORIGINAL).andExpect(status().isOk()).andReturn();
        String firstDevice = before.getResponse().getCookie(COOKIE).getValue();
        String oldAccess = JsonPath.read(before.getResponse().getContentAsString(), "$.accessToken");
        String secondDevice = login(ORIGINAL).andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE).getValue();
        String oldLink = issue(1);
        String link = issue(2);

        MvcResult result = reset(link, REPLACEMENT).andExpect(status().isNoContent()).andReturn();
        assertThat(audit(result)).containsExactlyInAnyOrder("PASSWORD_RESET_COMPLETED:SUCCESS:{}",
                "RESET_SESSIONS_REVOKED:SUCCESS:{}");
        String stored = jdbc.queryForObject("SELECT password_hash FROM users WHERE id = ?", String.class, userId);
        assertThat(stored).isNotEqualTo(REPLACEMENT);
        assertThat(passwords.matches(REPLACEMENT, stored)).isTrue();
        assertThat(passwords.matches(ORIGINAL, stored)).isFalse();
        assertThat(jdbc.queryForObject("SELECT balance FROM wallets WHERE user_id = ?", Long.class, userId)).isEqualTo(2300);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM refresh_sessions WHERE user_id = ? AND revoked_at IS NOT NULL
                """, Long.class, userId)).isEqualTo(2);
        login(ORIGINAL).andExpect(status().isUnauthorized());
        MvcResult after = login(REPLACEMENT).andExpect(status().isOk()).andReturn();
        String newAccess = JsonPath.read(after.getResponse().getContentAsString(), "$.accessToken");
        for (String path : List.of("/api/transfers", "/api/withdrawals")) {
            mvc.perform(post(path).header("Authorization", "Bearer " + oldAccess))
                    .andDo(this::remember).andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/api/withdrawals").header("Authorization", "Bearer " + newAccess)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"amount":1,"idempotencyKey":"after-password-change"}
                                """))
                .andExpect(status().isCreated());
        for (String device : List.of(firstDevice, secondDevice)) {
            mvc.perform(post("/api/auth/refresh").cookie(new Cookie(COOKIE, device)).header("X-FinWallet-CSRF", "1"))
                    .andDo(this::remember).andExpect(status().isUnauthorized());
        }
        rejected(link);
        rejected(oldLink);
    }

    @Test
    void expiredAndMalformedTokensShareTheSameResponseAndCleanupRespectsRetention() throws Exception {
        String token = issue(1);
        byte[] digest = hash(token);
        jdbc.update("""
                UPDATE password_reset_tokens SET created_at = clock_timestamp() - INTERVAL '16 minutes',
                    expires_at = clock_timestamp() - INTERVAL '1 minute' WHERE token_hash = ?
                """, digest);
        MvcResult expired = rejected(token);
        MvcResult invalid = rejected("malformed");
        assertThat(expired.getResponse().getContentAsString()).isEqualTo(invalid.getResponse().getContentAsString());
        assertThat(audit(expired)).containsExactly("PASSWORD_RESET_REJECTED:DENIED:{\"reason\": \"INVALID_RESET_TOKEN\"}");
        resets.purgeExpiredBatch();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM password_reset_tokens WHERE token_hash = ?", Long.class,
                digest)).isOne();
        jdbc.update("""
                UPDATE password_reset_tokens SET created_at = clock_timestamp() - INTERVAL '26 hours',
                    expires_at = clock_timestamp() - INTERVAL '25 hours' WHERE token_hash = ?
                """, digest);
        resets.purgeExpiredBatch();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM password_reset_tokens WHERE token_hash = ?", Long.class,
                digest)).isZero();
        login(ORIGINAL).andExpect(status().isOk());
    }

    @Test
    void passwordPolicyChecksCharactersAndBcryptByteLengthBeforeConsumingToken() throws Exception {
        String token = issue(1);
        for (String invalid : List.of("short", "a".repeat(73), "é".repeat(37))) {
            reset(token, invalid).andExpect(status().isBadRequest());
        }
        reset(token, "é".repeat(36)).andExpect(status().isNoContent());
    }

    @Test
    void concurrentUseOfTheSameTokenCommitsOnlyOneReset() throws Exception {
        String token = issue(1);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            List<Future<MvcResult>> results = new ArrayList<>();
            for (String password : List.of(REPLACEMENT, "Another-Recovery-Password")) {
                var request = resetRequest(token, password);
                results.add(executor.submit(() -> {
                    start.await();
                    return mvc.perform(request).andReturn();
                }));
            }
            start.countDown();
            var responses = new ArrayList<Integer>();
            for (var future : results) {
                MvcResult result = future.get(10, TimeUnit.SECONDS);
                remember(result);
                responses.add(result.getResponse().getStatus());
            }
            assertThat(responses).containsExactlyInAnyOrder(204, 400);
        }
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE actor_user_id = ? AND event_type = 'PASSWORD_RESET_COMPLETED'
                """, Long.class, userId)).isOne();
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FINWALLET_TEST_REDIS_PORT", matches = "[0-9]+")
    void redisThrottlesAccountAndIpWithoutChangingForgotResponse() throws Exception {
        MvcResult admitted = null;
        for (int i = 0; i < 5; i++) {
            admitted = forgot(email, nextIp());
        }
        assertThat(audit(admitted)).matches(events -> events.size() == 1 && events.getFirst().contains("RATE_FORGOT_ACCOUNT"));
        String peer = nextIp();
        MvcResult last = null;
        for (int i = 0; i < 5; i++) {
            last = forgot(UUID.randomUUID() + "@recovery.finwallet.test", peer);
        }
        assertThat(audit(last)).matches(events -> events.size() == 1 && events.getFirst().contains("RATE_FORGOT_IP"));
        assertThat(last.getResponse().getContentAsString()).isEqualTo(admitted.getResponse().getContentAsString());
        awaitWorker();
        assertThat(SMTP.getReceivedMessages()).hasSize(4);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "FINWALLET_TEST_REDIS_PORT", matches = "[0-9]+")
    void resetIpThrottlingDoesNotConsumeAnEligibleToken() throws Exception {
        String token = issue(1);
        String peer = nextIp();
        for (int i = 0; i < 6; i++) {
            mvc.perform(resetRequest("invalid", REPLACEMENT, peer)).andDo(this::remember)
                    .andExpect(status().isBadRequest());
        }
        MvcResult denied = mvc.perform(resetRequest(token, REPLACEMENT, peer)).andDo(this::remember)
                .andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After")).andReturn();
        assertThat(audit(denied)).anyMatch(event -> event.contains("RATE_RESET_IP"));
        reset(token, REPLACEMENT).andExpect(status().isNoContent());
    }

    private MvcResult forgot(String address, String peer) throws Exception {
        return mvc.perform(post(FORGOT).header("Host", "untrusted.example.test").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\"}".formatted(address)).with(request -> {
                            request.setRemoteAddr(peer);
                            return request;
                        })).andDo(this::remember).andExpect(status().isAccepted())
                .andExpect(header().string("Cache-Control", "no-store")).andReturn();
    }

    private ResultActions login(String password) throws Exception {
        return mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password)))
                .andDo(this::remember);
    }

    private ResultActions reset(String token, String password) throws Exception {
        return mvc.perform(resetRequest(token, password)).andDo(this::remember);
    }

    private MockHttpServletRequestBuilder resetRequest(String token, String password) {
        return resetRequest(token, password, nextIp());
    }

    private MockHttpServletRequestBuilder resetRequest(String token, String password, String peer) {
        return post(RESET).contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"%s\",\"newPassword\":\"%s\"}".formatted(token, password))
                .with(request -> {
                    request.setRemoteAddr(peer);
                    return request;
                });
    }

    private MvcResult rejected(String token) throws Exception {
        return reset(token, REPLACEMENT).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Invalid or expired reset token")).andReturn();
    }

    private String issue(int number) throws Exception {
        forgot(email, nextIp());
        return mailToken(number);
    }

    private String mailToken(int number) throws Exception {
        assertThat(SMTP.waitForIncomingEmail(6000, number)).isTrue();
        String body = SMTP.getReceivedMessages()[number - 1].getContent().toString();
        assertThat(body).contains("15 minutes");
        var matcher = MAIL_TOKEN.matcher(body);
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }

    private List<String> audit(MvcResult result) {
        return jdbc.queryForList("""
                SELECT event_type || ':' || outcome || ':' || metadata::text
                FROM audit_events WHERE correlation_id = ?
                """, String.class, UUID.fromString(result.getResponse().getHeader("X-Request-ID")));
    }

    private void remember(MvcResult result) {
        correlations.add(UUID.fromString(result.getResponse().getHeader("X-Request-ID")));
    }

    private void awaitWorker() throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        while (System.nanoTime() < deadline && (worker.getActiveCount() != 0 || worker.getQueueSize() != 0)) {
            Thread.sleep(20);
        }
        assertThat(worker.getActiveCount()).isZero();
        assertThat(worker.getQueueSize()).isZero();
    }

    private static String nextIp() {
        return "198.51.100." + NEXT_IP.incrementAndGet();
    }

    private static byte[] hash(String token) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
    }
}
