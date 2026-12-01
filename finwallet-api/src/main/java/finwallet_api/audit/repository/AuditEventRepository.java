package finwallet_api.audit.repository;

import finwallet_api.audit.dto.AuditEvent;
import finwallet_api.audit.dto.AuditEvent.Metadata;
import finwallet_api.audit.dto.AuditEvent.Outcome;
import finwallet_api.audit.dto.AuditEvent.Reason;
import finwallet_api.audit.dto.AuditEvent.Resource;
import finwallet_api.audit.dto.AuditEvent.Type;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AuditEventRepository {

    private final JdbcTemplate jdbc;

    public AuditEventRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void append(Type type, Long actorId, Resource resource, String resourceId, Outcome outcome,
                       UUID correlationId, Reason reason) {
        jdbc.update("""
                INSERT INTO audit_events (event_type, actor_user_id, resource_type, resource_id,
                                          outcome, correlation_id, metadata)
                VALUES (?, ?, ?, ?, ?, ?, jsonb_strip_nulls(jsonb_build_object('reason', CAST(? AS text))))
                """, type.name(), actorId, resource.name(), resourceId, outcome.name(), correlationId,
                reason == null ? null : reason.name());
    }

    public List<AuditEvent> findPage(Type type, Resource resource, String resourceId, OffsetDateTime from,
                                     OffsetDateTime to, long offset, int limit) {
        var sql = new StringBuilder("""
                SELECT id, event_type, actor_user_id, resource_type, resource_id, outcome,
                       occurred_at, correlation_id, metadata ->> 'reason' AS reason
                FROM audit_events WHERE TRUE
                """);
        List<Object> arguments = new ArrayList<>();
        if (type != null) {
            sql.append(" AND event_type = ?");
            arguments.add(type.name());
        }
        if (resource != null) {
            sql.append(" AND resource_type = ?");
            arguments.add(resource.name());
        }
        if (resourceId != null) {
            sql.append(" AND resource_id = ?");
            arguments.add(resourceId);
        }
        if (from != null) {
            sql.append(" AND occurred_at >= ?");
            arguments.add(from);
        }
        if (to != null) {
            sql.append(" AND occurred_at < ?");
            arguments.add(to);
        }
        sql.append(" ORDER BY occurred_at DESC, id DESC LIMIT ? OFFSET ?");
        arguments.add(limit);
        arguments.add(offset);
        return jdbc.query(sql.toString(), (row, index) -> {
            String reason = row.getString("reason");
            return new AuditEvent(row.getLong("id"), Type.valueOf(row.getString("event_type")),
                    row.getObject("actor_user_id", Long.class), Resource.valueOf(row.getString("resource_type")),
                    row.getString("resource_id"), Outcome.valueOf(row.getString("outcome")),
                    row.getObject("occurred_at", OffsetDateTime.class), row.getObject("correlation_id", UUID.class),
                    new Metadata(reason == null ? null : Reason.valueOf(reason)));
        }, arguments.toArray());
    }
}
