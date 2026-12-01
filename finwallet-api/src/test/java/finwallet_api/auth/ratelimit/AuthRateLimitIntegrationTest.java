package finwallet_api.auth.ratelimit;

import finwallet_api.audit.service.AuditService;
import finwallet_api.auth.ratelimit.RateLimitProperties.Window;
import finwallet_api.common.security.JwtService;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "finwallet.auth.rate-limit.login-ip.limit=4",
        "finwallet.auth.rate-limit.login-ip.seconds=30",
        "finwallet.auth.rate-limit.login-pair.limit=3",
        "finwallet.auth.rate-limit.login-pair.seconds=45",
        "finwallet.auth.rate-limit.login-failures.limit=2",
        "finwallet.auth.rate-limit.login-failures.seconds=50",
        "finwallet.auth.rate-limit.account-throttle-seconds=40",
        "finwallet.auth.rate-limit.refresh-ip.limit=4",
        "finwallet.auth.rate-limit.refresh-ip.seconds=35",
        "finwallet.auth.rate-limit.registration-ip.limit=2",
        "finwallet.auth.rate-limit.trusted-proxies=192.0.2.250"
})
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "FINWALLET_TEST_REDIS_PORT", matches = "[0-9]+")
class AuthRateLimitIntegrationTest {

    private static final String PASSWORD = "Rate-Limit-Integration-Password";
    private static final String COOKIE = "finwallet_refresh";
    private static final AtomicInteger NEXT_IP = new AtomicInteger();

    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private StringRedisTemplate redis;
    @Autowired private RateLimitProperties policies;
    @Autowired private PasswordEncoder passwords;
    @Autowired private JwtService jwt;

    private final List<UUID> correlations = Collections.synchronizedList(new ArrayList<>());
    private long userId;
    private String email;

    @DynamicPropertySource
    static void configureRedis(DynamicPropertyRegistry registry) {
        registry.add("spring.data.redis.host", () -> "127.0.0.1");
        registry.add("spring.data.redis.port", AuthRateLimitIntegrationTest::redisPort);
        registry.add("spring.data.redis.username", () -> "");
        registry.add("spring.data.redis.password", () -> "");
        registry.add("spring.data.redis.ssl.enabled", () -> false);
        String namespace = "it-" + UUID.randomUUID();
        registry.add("finwallet.auth.rate-limit.namespace", () -> namespace);
    }

    @BeforeEach
    void createUserAndWallet() {
        email = UUID.randomUUID() + "@rate.finwallet.test";
        userId = jdbc.queryForObject("""
                INSERT INTO users (email, password_hash, full_name) VALUES (?, ?, 'Rate Fixture') RETURNING id
                """, Long.class, email, passwords.encode(PASSWORD));
        jdbc.update("INSERT INTO wallets (user_id) VALUES (?)", userId);
    }

    @AfterEach
    void cleanUp() {
        for (UUID id : correlations) {
            jdbc.update("DELETE FROM audit_events WHERE correlation_id = ?", id);
        }
        jdbc.update("DELETE FROM wallets WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM users WHERE id = ?", userId);
    }

    @Test
    void registrationAliasesShareAnIpBudgetAndRejectionCreatesNoAccount() throws Exception {
        String peer = nextIp();
        List<String> addresses = java.util.stream.IntStream.range(0, 3)
                .mapToObj(i -> UUID.randomUUID() + "@registration.finwallet.test").toList();
        try {
            registration("/api/users/register", peer, addresses.get(0)).andExpect(status().isCreated());
            registration("/api/auth/register", peer, addresses.get(1)).andExpect(status().isCreated());
            assertThat(reason(throttled(registration("/api/users/register", peer, addresses.get(2)), 60)))
                    .containsExactly("RATE_REGISTRATION_IP");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM users WHERE email = ?", Long.class,
                    addresses.get(2))).isZero();
        } finally {
            for (String address : addresses) {
                jdbc.update("DELETE FROM wallets WHERE user_id = (SELECT id FROM users WHERE email = ?)", address);
                jdbc.update("DELETE FROM users WHERE email = ?", address);
            }
        }
    }

    private ResultActions registration(String path, String peer, String address) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"%s","password":"Registration-Test-Password","fullName":"Registration Fixture"}
                        """.formatted(address)).with(request -> {
                    request.setRemoteAddr(peer);
                    return request;
                })).andDo(this::remember);
    }

    @Test
    void ipLimitCountsRequestsAcrossEmailsAndIgnoresSpoofedHeaders() throws Exception {
        String peer = nextIp();
        for (int attempt = 0; attempt < 4; attempt++) {
            login(peer, nextIp(), UUID.randomUUID() + "@rate.finwallet.test", "wrong")
                    .andExpect(status().isUnauthorized()).andExpect(content().string("Invalid email or password"));
        }
        MvcResult first = throttled(login(peer, nextIp(), email, PASSWORD), 30);
        MvcResult second = throttled(login(peer, nextIp(), email, PASSWORD), 30);
        assertThat(reason(first)).containsExactly("RATE_LOGIN_IP");
        assertThat(reason(second)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM refresh_sessions WHERE user_id = ?", Long.class, userId))
                .isZero();
    }

    @Test
    void pairLimitCountsSuccessfulLoginsButDoesNotBlockAnotherIp() throws Exception {
        String peer = nextIp();
        for (int attempt = 0; attempt < 3; attempt++) {
            login(peer, null, email, PASSWORD).andExpect(status().isOk())
                    .andExpect(jsonPath("$.tokenType").value("Bearer")).andExpect(header().exists("Set-Cookie"));
        }
        throttled(login(peer, null, email.toUpperCase(java.util.Locale.ROOT), PASSWORD), 45);
        login(nextIp(), null, email, PASSWORD).andExpect(status().isOk());
    }

    @Test
    void onlyCredentialFailuresCountAndUnknownEmailsUseTheSameResponses() throws Exception {
        String unknown = UUID.randomUUID() + "@rate.finwallet.test";
        jdbc.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", userId);
        for (int attempt = 0; attempt < 3; attempt++) {
            login(nextIp(), null, email, PASSWORD).andExpect(status().isForbidden());
        }
        jdbc.update("UPDATE users SET status = 'ACTIVE' WHERE id = ?", userId);

        for (String identity : List.of(email, unknown)) {
            for (int attempt = 0; attempt < 2; attempt++) {
                login(nextIp(), null, identity, "wrong").andExpect(status().isUnauthorized())
                        .andExpect(content().string("Invalid email or password"));
            }
            throttled(login(nextIp(), null, identity, PASSWORD), 40);
        }

        var keys = redis.keys("finwallet:" + policies.namespace() + ":auth:rl:v1:*");
        assertThat(keys).isNotEmpty().allSatisfy(key -> {
            assertThat(key).doesNotContain(email, unknown, PASSWORD);
            assertThat(redis.getExpire(key, TimeUnit.MILLISECONDS)).isPositive();
        });
    }

    @Test
    void trustedProxyUsesRightmostUntrustedHopAndRefreshDenialKeepsCookieUsable() throws Exception {
        String source = nextIp();
        String cookie = login(nextIp(), null, email, PASSWORD).andExpect(status().isOk())
                .andReturn().getResponse().getCookie(COOKIE).getValue();
        for (int i = 0; i < 4; i++) {
            cookie = refresh("192.0.2.250", nextIp() + ", " + source, cookie)
                    .andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE).getValue();
        }
        long tokensBefore = tokens();
        MvcResult denied = throttled(refresh("192.0.2.250", nextIp() + ", " + source, cookie), 35);
        assertThat(reason(denied)).containsExactly("RATE_REFRESH_IP");
        assertThat(denied.getResponse().getHeader("Set-Cookie")).isNull();
        assertThat(tokens()).isEqualTo(tokensBefore);
        refresh("192.0.2.250", nextIp(), cookie).andExpect(status().isOk());
    }

    @Test
    void concurrentHttpLoginsCannotExceedTheAccountFailureBudget() throws Exception {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Future<Integer>> responses = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                String peer = nextIp();
                responses.add(executor.submit(() -> {
                    start.await();
                    return login(peer, null, email, "wrong").andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            var statuses = new ArrayList<Integer>();
            for (var response : responses) {
                statuses.add(response.get(10, TimeUnit.SECONDS));
            }
            assertThat(statuses).containsExactlyInAnyOrder(401, 401, 429, 429, 429, 429, 429, 429);
        }
    }

    @Test
    void luaCountersRecoverAfterTtlAndUseOneSharedBudgetAcrossIndependentClients() throws Exception {
        var counter = new RedisRateLimitStore(redis);
        String key = "finwallet:ttl-test:" + UUID.randomUUID();
        Window shortWindow = new Window(1, 1);
        assertThat(counter.hit(key, shortWindow)).isZero();
        assertThat(counter.hit(key, shortWindow)).isBetween(1L, 1000L);
        String accountKey = "finwallet:ttl-test:{" + UUID.randomUUID() + "}";
        assertThat(counter.reserve(accountKey, "one", shortWindow)).isZero();
        counter.finish(accountKey, "one", shortWindow, 1, true);
        assertThat(counter.reserve(accountKey, "two", shortWindow)).isBetween(1L, 1000L);
        assertTimeout(Duration.ofSeconds(4), () -> {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while ((redis.hasKey(key) || redis.hasKey(accountKey + ":failures")) && System.nanoTime() < end) {
                Thread.sleep(25);
            }
            assertThat(redis.hasKey(key)).isFalse();
        });
        assertThat(counter.hit(key, shortWindow)).isZero();
        assertThat(counter.reserve(accountKey, "three", shortWindow)).isZero();
        counter.finish(accountKey, "three", shortWindow, 1, false);

        var factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration("127.0.0.1", redisPort()));
        factory.afterPropertiesSet();
        try (var executor = Executors.newFixedThreadPool(12)) {
            var addresses = new ClientAddress(policies, "none");
            var audit = mock(AuditService.class);
            var instanceA = new AuthRateLimiter(policies, counter, addresses, audit);
            var instanceB = new AuthRateLimiter(policies,
                    new RedisRateLimitStore(new StringRedisTemplate(factory)), addresses, audit);
            var start = new CountDownLatch(1);
            List<Future<AuthRateLimiter.LoginAttempt>> attempts = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                var instance = i % 2 == 0 ? instanceA : instanceB;
                var request = new MockHttpServletRequest();
                request.setRemoteAddr(nextIp());
                attempts.add(executor.submit(() -> {
                    start.await();
                    return instance.checkAccount(request, email);
                }));
            }
            start.countDown();
            var allowed = new ArrayList<AuthRateLimiter.LoginAttempt>();
            for (var future : attempts) {
                var attempt = future.get(10, TimeUnit.SECONDS);
                if (attempt.retryMillis() == 0) {
                    allowed.add(attempt);
                }
            }
            assertThat(allowed).hasSize(2).allMatch(AuthRateLimiter.LoginAttempt::distributed);
            instanceA.finish(allowed.get(0), true);
            instanceB.finish(allowed.get(1), true);
            var freshPeer = new MockHttpServletRequest();
            freshPeer.setRemoteAddr(nextIp());
            assertThat(instanceB.checkAccount(freshPeer, email).retryMillis()).isBetween(1L, 40_000L);
        } finally {
            factory.destroy();
        }
    }

    @Test
    void redisTimeoutUsesLocalLimitsAndRecoversWithoutAffectingWalletReads() throws Exception {
        String peer = nextIp();
        redis.execute((RedisCallback<Object>) connection -> connection.execute("CLIENT",
                "PAUSE".getBytes(StandardCharsets.US_ASCII), "1400".getBytes(StandardCharsets.US_ASCII),
                "ALL".getBytes(StandardCharsets.US_ASCII)));
        for (int i = 0; i < 2; i++) {
            login(peer, null, UUID.randomUUID() + "@rate.finwallet.test", "wrong").andExpect(status().isUnauthorized());
        }
        MvcResult fallback = throttled(login(peer, null, email, PASSWORD), 30);
        assertThat(reason(fallback)).containsExactly("RATE_LOGIN_IP");
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/api/auth/refresh").header("X-FinWallet-CSRF", "1"))
                    .andDo(this::remember).andExpect(status().isUnauthorized());
        }
        throttled(mvc.perform(post("/api/auth/refresh").header("X-FinWallet-CSRF", "1"))
                .andDo(this::remember), 35);
        mvc.perform(get("/api/wallets/me").header("Authorization", "Bearer " + jwt.generateToken(email, userId)))
                .andExpect(status().isOk());
        Thread.sleep(2250);
        login(peer, null, email, PASSWORD).andExpect(status().isOk());
    }

    private static int redisPort() {
        return Integer.parseInt(System.getenv("FINWALLET_TEST_REDIS_PORT"));
    }

    private static String nextIp() {
        return "192.0.2." + NEXT_IP.incrementAndGet();
    }

    private ResultActions login(String peer, String forwarded, String identity, String password) throws Exception {
        var request = post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email":"%s","password":"%s"}
                        """.formatted(identity, password))
                .with(servlet -> {
                    servlet.setRemoteAddr(peer);
                    return servlet;
                });
        if (forwarded != null) {
            request.header("X-Forwarded-For", forwarded);
        }
        return mvc.perform(request).andDo(this::remember);
    }

    private ResultActions refresh(String peer, String forwarded, String cookie) throws Exception {
        return mvc.perform(post("/api/auth/refresh").header("X-FinWallet-CSRF", "1")
                        .header("X-Forwarded-For", forwarded).cookie(new Cookie(COOKIE, cookie))
                        .with(servlet -> {
                            servlet.setRemoteAddr(peer);
                            return servlet;
                        })).andDo(this::remember);
    }

    private MvcResult throttled(ResultActions result, int maxSeconds) throws Exception {
        MvcResult response = result.andExpect(status().isTooManyRequests())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.error").value("Too Many Requests"))
                .andExpect(jsonPath("$.message").value("Try again later"))
                .andExpect(header().string("Cache-Control", "no-store")).andReturn();
        assertThat(Integer.parseInt(response.getResponse().getHeader("Retry-After"))).isBetween(1, maxSeconds);
        return response;
    }

    private List<String> reason(MvcResult result) {
        return jdbc.queryForList("""
                SELECT metadata ->> 'reason' FROM audit_events WHERE correlation_id = ?
                    AND event_type = 'ACCESS_DENIED' AND outcome = 'DENIED' AND resource_id = 'AUTH_API'
                """, String.class, UUID.fromString(result.getResponse().getHeader("X-Request-ID")));
    }

    private void remember(MvcResult result) {
        correlations.add(UUID.fromString(result.getResponse().getHeader("X-Request-ID")));
    }

    private long tokens() {
        return jdbc.queryForObject("""
                SELECT count(*) FROM refresh_tokens t JOIN refresh_sessions s ON t.session_id = s.id
                WHERE s.user_id = ?
                """, Long.class, userId);
    }
}
