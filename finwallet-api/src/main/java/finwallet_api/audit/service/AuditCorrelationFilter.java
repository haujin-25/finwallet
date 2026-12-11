package finwallet_api.audit.service;

import finwallet_api.common.observability.OperationalLog;
import finwallet_api.common.observability.OperationalTracing;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Context;
import org.springframework.web.servlet.HandlerMapping;
import static finwallet_api.common.observability.OperationalLog.*;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class AuditCorrelationFilter extends OncePerRequestFilter {

    private static final String ATTRIBUTE = AuditCorrelationFilter.class.getName() + ".correlationId";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = correlationId(request).toString();
        response.setHeader(OperationalLog.REQUEST_HEADER, requestId);
        response.setHeader(OperationalLog.CORRELATION_HEADER, requestId);
        long start = System.nanoTime();
        try (var scope = OperationalLog.scope(requestId, null);
             var trace = OperationalTracing.start(Origin.backend, OperationalTracing.Operation.http,
                     SpanKind.SERVER, Context.root())) {
            try {
                chain.doFilter(request, response);
            } catch (IOException | ServletException | RuntimeException failure) {
                trace.failed();
                emit(Origin.backend, LogEvent.http_failed, Operation.http, Result.failed, start, null);
                throw failure;
            } finally {
                trace.route(request.getMethod(), request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
            }
            int status = response.getStatus();
            trace.httpStatus(status);
            if (!"/health/ready".equals(request.getRequestURI()) || status >= 400) {
                emit(Origin.backend, LogEvent.http_completed, Operation.http, httpOutcome(status), start, status);
            }
        }
    }

    static UUID currentId() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            return correlationId(attributes.getRequest());
        }
        return UUID.randomUUID();
    }

    static UUID correlationId(HttpServletRequest request) {
        if (request.getAttribute(ATTRIBUTE) instanceof UUID id) {
            return id;
        }
        UUID id = UUID.randomUUID();
        request.setAttribute(ATTRIBUTE, id);
        return id;
    }
}
