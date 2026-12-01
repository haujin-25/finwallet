package finwallet_api.auth.ratelimit;

import finwallet_api.auth.ratelimit.RateLimitProperties.Window;

interface RateLimitStore {

    // A zero result admits the request. Positive values are remaining milliseconds.
    long hit(String key, Window window);

    long reserve(String key, String attempt, Window window);

    void finish(String key, String attempt, Window window, int throttleSeconds, boolean failed);
}
