package finwallet_api.funding.repository;

import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class WithdrawalQueries {

    private final JdbcTemplate jdbc;

    public WithdrawalQueries(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public OffsetDateTime now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class);
    }

    public List<String> due(int limit) {
        return jdbc.queryForList("""
                SELECT reference FROM funding_operations WHERE next_action_at <= statement_timestamp()
                ORDER BY next_action_at, id LIMIT ?
                """, String.class, limit);
    }
}
