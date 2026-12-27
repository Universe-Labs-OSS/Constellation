package lab.universe.constellation.eventlog.unit;

import lab.universe.constellation.eventlog.api.EventLogMetrics;
import lab.universe.constellation.eventlog.application.command.PrepareEventTransactionCommand;
import lab.universe.constellation.eventlog.application.service.EventLogWriter;
import lab.universe.constellation.eventlog.domain.*;
import java.time.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

class EventLogWriterTest {
    private final EventLogMetrics metrics = new EventLogMetrics();
    private final EventServiceCode service = new EventServiceCode("TEST");
    private final PrepareEventTransactionCommand command = new PrepareEventTransactionCommand(
            new EventTrace(new EventId("event"), service, Instant.now(), 1), service, "test", Instant.now());

    @Test
    void dropsOverflowAndDrainsOnClose() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CompletableFuture<Void>();
        var writer = new EventLogWriter(batch -> {
            entered.countDown();
            release.join();
        }, metrics, 1, 1, Duration.ofMillis(10), Duration.ofSeconds(2));
        try (writer) {
            writer.submit(command);
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            writer.submit(command);
            writer.submit(command);
            assertThat(metrics.droppedCommands()).isOne();
            release.complete(null);
        }
        assertThat(metrics.savedCommands()).isEqualTo(2);
        writer.submit(command);
        assertThat(metrics.droppedCommands()).isEqualTo(2);
    }

    @Test
    void continuesAfterBatchFailure() {
        var attempts = new AtomicInteger();
        try (var writer = new EventLogWriter(batch -> {
            if (attempts.incrementAndGet() == 1) throw new IllegalStateException();
        }, metrics, 4, 2, Duration.ofSeconds(1), Duration.ofSeconds(2))) {
            writer.submit(command);
            writer.submit(command);
            writer.submit(command);
        }
        assertThat(metrics.failedCommands()).isEqualTo(2);
        assertThat(metrics.savedCommands()).isOne();
        assertThat(attempts.get()).isEqualTo(2);
    }

    @Test
    void boundsShutdownWhenStorageBlocks() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CompletableFuture<Void>();
        var writer = new EventLogWriter(batch -> {
            entered.countDown();
            release.join();
        }, metrics, 2, 1, Duration.ofMillis(10), Duration.ofMillis(50));
        try {
            writer.submit(command);
            assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
            writer.submit(command);
            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(2), writer::close);
            assertThat(metrics.droppedCommands()).isOne();
        } finally {
            release.complete(null);
        }
    }
}
