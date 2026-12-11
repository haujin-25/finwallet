package finwallet_api.common.observability;

import static finwallet_api.common.observability.OperationalLog.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

class OperationalLogTest {

    @Test
    void serializesOnlyAllowedFieldsAndIsolatesSinkFailure() {
        String id = UUID.randomUUID().toString();
        String canary = "synthetic-secret\nforged-log-line";
        var output = new AtomicReference<String>();
        try (var context = scope(id, canary)) {
            MDC.put("authorization", canary);
            write(output::set, Origin.backend, LogEvent.http_completed, Operation.http,
                    Result.rejected, System.nanoTime(), 401);
            assertThatCode(() -> write(line -> { throw new IllegalStateException(canary); },
                    Origin.backend, LogEvent.http_failed, Operation.http, Result.failed, System.nanoTime(), null))
                    .doesNotThrowAnyException();
        }
        var json = JsonMapper.builder().build().readTree(output.get());
        assertThat(json.path("correlationId").asString()).isEqualTo(id);
        assertThat(json.path("requestId").asString()).isEqualTo(id);
        assertThat(json.path("timestamp").asString()).endsWith("Z");
        assertThat(json.path("level").asString()).isEqualTo("INFO");
        assertThat(json.path("event").asString()).isEqualTo("http_completed");
        assertThat(json.path("outcome").asString()).isEqualTo("rejected");
        assertThat(output.get()).doesNotContain("synthetic-secret", "authorization", "forged-log-line");
    }

    @Test
    void restoresNestedContextAndDoesNotShareItWithAsyncWork() {
        String root = UUID.randomUUID().toString();
        try (var parent = scope(root, null)) {
            String linked = UUID.randomUUID().toString();
            try (var nested = scope(linked, root)) {
                assertThat(correlationId()).isEqualTo(root);
                assertThat(MDC.get("requestId")).isEqualTo(linked);
                assertThat(CompletableFuture.supplyAsync(OperationalLog::correlationId).join()).isNull();
            }
            assertThat(MDC.get("requestId")).isEqualTo(root);
        }
        assertThat(correlationId()).isNull();
    }

    @Test
    void reportsCommitRollbackAndReplayOnlyAfterTransactionCompletion() {
        PrintStream previous = System.out;
        var output = new ByteArrayOutputStream();
        try (var sink = new PrintStream(output, true, StandardCharsets.UTF_8)) {
            System.setOut(sink);
            complete(output, Result.committed, TransactionSynchronization.STATUS_ROLLED_BACK);
            complete(output, Result.committed, TransactionSynchronization.STATUS_COMMITTED);
            complete(output, Result.replay, TransactionSynchronization.STATUS_COMMITTED);
        } finally {
            System.setOut(previous);
        }
        assertThat(output.toString(StandardCharsets.UTF_8).lines().map(line ->
                JsonMapper.builder().build().readTree(line).path("outcome").asString()))
                .containsExactly("rolled_back", "committed", "replay");
    }

    private static void complete(ByteArrayOutputStream output, Result outcome, int status) {
        TransactionSynchronizationManager.initSynchronization();
        try {
            int before = output.size();
            afterCompletion(LogEvent.transfer, Operation.post_transfer, outcome, System.nanoTime());
            assertThat(output.size()).isEqualTo(before);
            TransactionSynchronizationManager.getSynchronizations().forEach(sync -> sync.afterCompletion(status));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
