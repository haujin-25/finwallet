package finwallet_api.common.observability;

import static finwallet_api.common.observability.OperationalTracing.Operation.*;
import static finwallet_api.common.observability.OperationalLog.Origin.*;
import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.net.URI;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;

class OperationalTracingTest {
    private static final String TRACE = "abc123abc123abc123abc123abc123ab";
    private static final String HEADER = "00-" + TRACE + "-0123456789abcdef-01";

    @Test
    void capturesCompletedAndSanitizedParentChain() {
        var capture = new Capture();
        try (var provider = OperationalTracing.provider(1, capture);
             var server = OperationalTracing.start(provider, backend, http, SpanKind.SERVER, Context.root())) {
            server.route("GET", "/api/wallets/{id}");
            try (var client = OperationalTracing.start(provider, backend, retrieve, SpanKind.CLIENT, Context.current())) {
                var request = HttpRequest.newBuilder(URI.create("https://example.test/account-canary?token=credential-canary"));
                OperationalTracing.inject(request);
                var headers = request.build().headers();
                assertThat(headers.map()).containsOnlyKeys("traceparent");
                try (var peer = OperationalTracing.start(provider, gateway, retrieve, SpanKind.SERVER,
                        OperationalTracing.authenticatedParent(true, headers.allValues("traceparent")))) {
                    assertThat(peer.span().getSpanContext().getTraceId()).isEqualTo(server.span().getSpanContext().getTraceId());
                    peer.httpStatus(403);
                }
                client.httpStatus(503);
            }
        }
        assertThat(capture.spans).hasSize(3);
        SpanData peer = capture.spans.get(0), client = capture.spans.get(1), server = capture.spans.get(2);
        assertThat(peer.getParentSpanId()).isEqualTo(client.getSpanId());
        assertThat(client.getParentSpanId()).isEqualTo(server.getSpanId());
        assertThat(peer.getStatus().getStatusCode()).isEqualTo(StatusCode.UNSET);
        assertThat(client.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
        assertThat(server.getName()).isEqualTo("GET /api/wallets/{id}");
        assertThat(capture.spans).allSatisfy(span -> {
            assertThat(span.getEndEpochNanos()).isGreaterThanOrEqualTo(span.getStartEpochNanos());
            assertThat(span.toString()).doesNotContain("canary");
        });
    }

    @Test
    void rejectsPublicAndMalformedParentsAndHonorsSampling() {
        assertThat(Span.fromContext(OperationalTracing.authenticatedParent(true, List.of(HEADER)))
                .getSpanContext().getTraceId()).isEqualTo(TRACE);
        for (var malformed : List.of(List.of(HEADER, HEADER), List.of("a".repeat(9000)),
                List.of("00-" + "0".repeat(32) + "-0123456789abcdef-01"), List.of(HEADER + "x"))) {
            assertThat(Span.fromContext(OperationalTracing.authenticatedParent(true, malformed))
                    .getSpanContext().isValid()).isFalse();
        }
        var capture = new Capture();
        try (var provider = OperationalTracing.provider(0, capture);
             var scope = OperationalTracing.start(provider, backend, http, SpanKind.SERVER,
                     OperationalTracing.authenticatedParent(false, List.of(HEADER)))) {
            assertThat(scope.span().getSpanContext().isValid()).isTrue();
            assertThat(scope.span().getSpanContext().getTraceId()).isNotEqualTo(TRACE);
            assertThat(scope.span().getSpanContext().isSampled()).isFalse();
        }
        assertThat(capture.spans).isEmpty();
    }

    @Test
    void restoresContextAndStartsIndependentWorkerRoot() throws Exception {
        var capture = new Capture();
        try (var provider = OperationalTracing.provider(1, capture);
             var worker = Executors.newSingleThreadExecutor();
             var root = OperationalTracing.start(provider, backend, http, SpanKind.SERVER, Context.root())) {
            String original = root.span().getSpanContext().getTraceId();
            String scheduled = worker.submit(() -> {
                assertThat(Span.current().getSpanContext().isValid()).isFalse();
                try (var job = OperationalTracing.start(provider, backend, gateway_dispatch, SpanKind.INTERNAL, Context.root())) {
                    job.failed();
                    return Span.current().getSpanContext().getTraceId();
                }
            }).get();
            assertThat(scheduled).isNotEqualTo(original);
            assertThat(worker.submit(() -> Span.current().getSpanContext().isValid()).get()).isFalse();
            assertThat(Span.current().getSpanContext().getTraceId()).isEqualTo(original);
        }
        assertThat(Span.current().getSpanContext().isValid()).isFalse();
    }

    private static final class Capture implements SpanExporter {
        private final List<SpanData> spans = new ArrayList<>();
        public CompletableResultCode export(Collection<SpanData> finished) {
            spans.addAll(finished);
            return CompletableResultCode.ofSuccess();
        }
        public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
        public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
    }
}
