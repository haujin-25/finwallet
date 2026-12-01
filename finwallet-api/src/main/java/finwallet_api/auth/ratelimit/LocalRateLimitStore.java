package finwallet_api.auth.ratelimit;

import finwallet_api.auth.ratelimit.RateLimitProperties.Window;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

final class LocalRateLimitStore implements RateLimitStore {

    private static final long LEASE_MILLIS = 30_000;
    private final Map<String, Entry> entries = new HashMap<>();
    private final LongSupplier clock;
    private final int capacity;
    private long nextSweepAt = Long.MIN_VALUE;

    LocalRateLimitStore(int capacity) {
        this(capacity, () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime()));
    }

    LocalRateLimitStore(int capacity, LongSupplier clock) {
        this.capacity = capacity;
        this.clock = clock;
    }

    @Override
    public synchronized long hit(String key, Window window) {
        long now = clock.getAsLong();
        Entry entry = acquire(key, now);
        if (entry == null) {
            return 1000;
        }
        if (entry.count >= window.limit()) {
            return entry.until - now;
        }
        if (entry.count++ == 0) {
            entry.until = now + window.millis();
        }
        return 0;
    }

    @Override
    public synchronized long reserve(String key, String attempt, Window window) {
        long now = clock.getAsLong();
        Entry entry = acquire(key, now);
        if (entry == null) {
            return 1000;
        }
        if (entry.count >= window.limit()) {
            return entry.until - now;
        }
        if (entry.count + entry.pending.size() >= window.limit()) {
            long soonest = entry.pending.values().stream().mapToLong(Long::longValue).min().orElseThrow();
            return Math.min(soonest, entry.count == 0 ? Long.MAX_VALUE : entry.until) - now;
        }
        entry.pending.put(attempt, now + LEASE_MILLIS);
        return 0;
    }

    @Override
    public synchronized void finish(String key, String attempt, Window window, int throttleSeconds, boolean failed) {
        long now = clock.getAsLong();
        Entry entry = entries.get(key);
        if (entry == null) {
            return;
        }
        entry.expire(now);
        if (entry.pending.remove(attempt) != null && failed) {
            entry.count++;
            if (entry.count >= window.limit()) {
                entry.until = now + throttleSeconds * 1000L;
            } else if (entry.count == 1) {
                entry.until = now + window.millis();
            }
        }
        if (entry.count == 0 && entry.pending.isEmpty()) {
            entries.remove(key);
        }
    }

    private Entry acquire(String key, long now) {
        Entry existing = entries.get(key);
        if (existing != null) {
            existing.expire(now);
            return existing;
        }
        if (entries.size() >= capacity) {
            if (now < nextSweepAt) {
                return null;
            }
            nextSweepAt = now + 1000;
            entries.values().removeIf(entry -> {
                entry.expire(now);
                return entry.count == 0 && entry.pending.isEmpty();
            });
            if (entries.size() >= capacity) {
                return null;
            }
        }
        Entry created = new Entry();
        entries.put(key, created);
        return created;
    }

    private static final class Entry {
        private final Map<String, Long> pending = new HashMap<>();
        private int count;
        private long until;

        private void expire(long now) {
            if (count > 0 && until <= now) {
                count = 0;
            }
            pending.values().removeIf(deadline -> deadline <= now);
        }
    }
}
