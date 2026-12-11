package finwallet_api.common.observability;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
class WithdrawalMetricsSnapshot {
    private static final int LIMIT = 10_000;
    private static final int STALE_SECONDS = 120;
    private static final String QUERY = """
            WITH active AS (
                SELECT 1 FROM funding_operations
                WHERE next_action_at IS NOT NULL AND operation_type = 'WITHDRAWAL'
                    AND status = 'PENDING' AND original_funding_id IS NULL
                    AND withdrawal_state IN ('AWAITING_DISPATCH','PROCESSING')
                ORDER BY next_action_at, id LIMIT ?
            ), unknown AS (
                SELECT review_required_at FROM funding_operations
                WHERE withdrawal_state = 'UNKNOWN' AND operation_type = 'WITHDRAWAL'
                    AND status = 'PENDING' AND original_funding_id IS NULL
                ORDER BY review_required_at, id LIMIT ?
            )
            SELECT (SELECT count(*) FROM active) AS active_count, count(*) AS unknown_count,
                   extract(epoch FROM min(review_required_at))::double precision AS oldest
            FROM unknown
            """;

    private record Snapshot(long active, long unknown, Double oldest, long refreshedAt) {}

    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final boolean enabled;
    private final ScheduledExecutorService refreshWorker;
    private volatile Snapshot last;

    @Autowired
    WithdrawalMetricsSnapshot(DataSource database, MeterRegistry meters,
                              @Value("${management.server.port:-1}") int managementPort) {
        this(database, meters, managementPort >= 0, Clock.systemUTC());
    }

    WithdrawalMetricsSnapshot(DataSource database, MeterRegistry meters, boolean enabled, Clock clock) {
        jdbc = new JdbcTemplate(database);
        jdbc.setQueryTimeout(2);
        this.clock = clock;
        this.enabled = enabled;
        refreshWorker = enabled ? Executors.newSingleThreadScheduledExecutor(
                Thread.ofPlatform().daemon().name("withdrawal-metrics").factory()) : null;
        Gauge.builder("finwallet.withdrawals.pending", this, WithdrawalMetricsSnapshot::pending).register(meters);
        Gauge.builder("finwallet.withdrawals.unknown", this, WithdrawalMetricsSnapshot::unknown).register(meters);
        Gauge.builder("finwallet.withdrawals.oldest.unknown.age.seconds", this,
                WithdrawalMetricsSnapshot::oldestAge).register(meters);
        Gauge.builder("finwallet.withdrawals.snapshot.timestamp.seconds", this, source -> {
            var snapshot = source.last;
            return snapshot == null ? Double.NaN : snapshot.refreshedAt();
        }).register(meters);
        Gauge.builder("finwallet.withdrawals.snapshot.truncated", this, source -> {
            var snapshot = source.fresh();
            return snapshot == null ? Double.NaN : snapshot.active() + snapshot.unknown() > LIMIT ? 1 : 0;
        }).register(meters);
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        if (enabled) refreshWorker.scheduleWithFixedDelay(this::refresh, 0, 60, TimeUnit.SECONDS);
    }

    @PreDestroy
    void close() {
        if (enabled) refreshWorker.shutdownNow();
    }

    void refresh() {
        try {
            last = jdbc.queryForObject(QUERY, (row, index) -> new Snapshot(row.getLong("active_count"),
                    row.getLong("unknown_count"), row.getObject("oldest", Double.class), now()), LIMIT + 1, LIMIT + 1);
        } catch (RuntimeException unavailable) {
            // Last successful refresh remains visible. Expired values are unavailable.
        }
    }

    private long now() {
        return clock.instant().getEpochSecond();
    }

    private Snapshot fresh() {
        var snapshot = last;
        return snapshot != null && now() - snapshot.refreshedAt() < STALE_SECONDS ? snapshot : null;
    }

    private double pending() {
        var snapshot = fresh();
        if (snapshot == null) return Double.NaN;
        long total = snapshot.active() + snapshot.unknown();
        return total <= LIMIT ? total : Double.NaN;
    }

    private double unknown() {
        var snapshot = fresh();
        return snapshot != null && snapshot.unknown() <= LIMIT ? snapshot.unknown() : Double.NaN;
    }

    private double oldestAge() {
        var snapshot = fresh();
        if (snapshot == null) return Double.NaN;
        return snapshot.oldest() == null ? 0 : Math.max(0, now() - snapshot.oldest());
    }
}
