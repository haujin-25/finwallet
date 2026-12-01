package finwallet_api.auth.ratelimit;

import finwallet_api.auth.ratelimit.RateLimitProperties.Window;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

@Component
final class RedisRateLimitStore implements RateLimitStore {

    private static final RedisScript<Long> COUNTER =
            RedisScript.of(new ClassPathResource("redis/auth-counter.lua"), Long.class);
    private static final RedisScript<Long> ATTEMPT =
            RedisScript.of(new ClassPathResource("redis/auth-attempt.lua"), Long.class);

    private final StringRedisTemplate redis;

    RedisRateLimitStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public long hit(String key, Window window) {
        return redis.execute(COUNTER, List.of(key), Integer.toString(window.limit()), Long.toString(window.millis()));
    }

    @Override
    public long reserve(String key, String attempt, Window window) {
        return attempt(key, "reserve", attempt, window, 0);
    }

    @Override
    public void finish(String key, String attempt, Window window, int throttleSeconds, boolean failed) {
        attempt(key, failed ? "failure" : "release", attempt, window, throttleSeconds);
    }

    private long attempt(String key, String operation, String attempt, Window window, int throttleSeconds) {
        return redis.execute(ATTEMPT, List.of(key + ":failures", key + ":pending"), operation, attempt,
                Integer.toString(window.limit()), Long.toString(window.millis()), Long.toString(throttleSeconds * 1000L));
    }
}
