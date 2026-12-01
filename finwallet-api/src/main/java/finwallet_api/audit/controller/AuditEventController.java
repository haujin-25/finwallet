package finwallet_api.audit.controller;

import finwallet_api.audit.dto.AuditEvent;
import finwallet_api.audit.dto.AuditEvent.Resource;
import finwallet_api.audit.dto.AuditEvent.Type;
import finwallet_api.audit.repository.AuditEventRepository;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class AuditEventController {

    private final AuditEventRepository repository;

    public AuditEventController(AuditEventRepository repository) {
        this.repository = repository;
    }

    @GetMapping("/api/admin/audit-events")
    @PreAuthorize("hasRole('ADMIN')")
    public Page auditEvents(
            @RequestParam(defaultValue = "0") @PositiveOrZero int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            @RequestParam(required = false) Type eventType,
            @RequestParam(required = false) Resource resourceType,
            @RequestParam(required = false) @Size(min = 1, max = 64) String resourceId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime to) {
        if (from != null && to != null && !from.isBefore(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "from must precede to");
        }
        List<AuditEvent> events = repository.findPage(eventType, resourceType, resourceId, from, to,
                (long) page * size, size + 1);
        boolean hasNext = events.size() > size;
        return new Page(hasNext ? List.copyOf(events.subList(0, size)) : events, page, size, hasNext);
    }

    public record Page(List<AuditEvent> items, int page, int size, boolean hasNext) {}
}
