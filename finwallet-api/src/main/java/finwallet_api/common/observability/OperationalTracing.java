package finwallet_api.common.observability;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.SpanLimits;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.net.http.HttpRequest;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

public final class OperationalTracing {
    public enum Operation {
        http, dispatch, retrieve, callback, gateway_dispatch, withdrawal_sweep
    }

    private static final String HEADER = "traceparent";
    private static final Pattern VERSION_ZERO = Pattern.compile("00-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}");
    private static final Pattern ROUTE = Pattern.compile("/[a-zA-Z0-9_/{}/.-]{0,126}");
    private static final Set<String> METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
    private static final W3CTraceContextPropagator W3C = W3CTraceContextPropagator.getInstance();
    private static final TextMapGetter<String> TRACE_ONLY = new TextMapGetter<>() {
        public Iterable<String> keys(String carrier) { return List.of(HEADER); }
        public String get(String carrier, String key) { return HEADER.equals(key) ? carrier : null; }
    };

    private static final SdkTracerProvider PROVIDER = provider(sampleRate(System.getenv("FINWALLET_TRACE_SAMPLE_RATE")),
            "true".equals(System.getenv("FINWALLET_TRACE_EVIDENCE")) ? new EvidenceExporter() : null);

    private OperationalTracing() {}

    static SdkTracerProvider provider(double ratio, SpanExporter exporter) {
        var builder = SdkTracerProvider.builder()
                .setSampler(io.opentelemetry.sdk.trace.samplers.Sampler.parentBased(
                        io.opentelemetry.sdk.trace.samplers.Sampler.traceIdRatioBased(ratio)))
                .setSpanLimits(SpanLimits.builder().setMaxNumberOfAttributes(1)
                        .setMaxAttributeValueLength(128).setMaxNumberOfEvents(0).build());
        if (exporter != null) builder.addSpanProcessor(SimpleSpanProcessor.create(exporter));
        return builder.build();
    }

    static double sampleRate(String configured) {
        if (configured == null) return 0.1;
        try {
            double ratio = Double.parseDouble(configured);
            return ratio >= 0 && ratio <= 1 ? ratio : 0.1;
        } catch (NumberFormatException invalid) {
            return 0.1;
        }
    }

    public static Boundary start(OperationalLog.Origin origin, Operation operation, SpanKind kind, Context parent) {
        return start(PROVIDER, origin, operation, kind, parent);
    }

    static Boundary start(SdkTracerProvider provider, OperationalLog.Origin origin, Operation operation,
                          SpanKind kind, Context parent) {
        var span = provider.get(origin.name()).spanBuilder(operation.name())
                .setParent(parent).setSpanKind(kind).startSpan();
        return new Boundary(span, parent.with(span).makeCurrent());
    }

    public static Context authenticatedParent(boolean authenticated, List<String> values) {
        if (!authenticated || values == null || values.size() != 1) return Context.root();
        String value = values.getFirst();
        if (value.length() != 55 || !VERSION_ZERO.matcher(value).matches()) return Context.root();
        return W3C.extract(Context.root(), value, TRACE_ONLY);
    }

    public static void inject(HttpRequest.Builder request) {
        W3C.inject(Context.current(), request, (carrier, name, value) -> {
            if (HEADER.equals(name)) carrier.setHeader(name, value);
        });
    }

    public record Boundary(Span span, Scope scope) implements AutoCloseable {
        public void httpStatus(int status) {
            if (status >= 500 || status < 0) failed();
        }

        public void failed() { span.setStatus(StatusCode.ERROR); }

        public void route(String method, Object template) {
            if (METHODS.contains(method) && template instanceof String pattern && ROUTE.matcher(pattern).matches()) {
                span.updateName(method + " " + pattern);
                span.setAttribute("http.route", pattern);
            }
        }

        @Override
        public void close() {
            try {
                span.end();
            } finally {
                scope.close();
            }
        }
    }

    private static final class EvidenceExporter implements SpanExporter {
        private final AtomicInteger remaining = new AtomicInteger(512);

        @Override
        public CompletableResultCode export(Collection<SpanData> spans) {
            for (SpanData data : spans) {
                if (remaining.getAndUpdate(count -> Math.max(0, count - 1)) == 0) break;
                OperationalLog.traceCompleted(data);
            }
            return CompletableResultCode.ofSuccess();
        }

        public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
        public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
    }
}
