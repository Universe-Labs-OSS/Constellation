package lab.universe.constellation.eventlog.application.service;

import lab.universe.constellation.eventlog.api.EventLogMetrics;
import lab.universe.constellation.eventlog.application.command.EventLogCommand;
import lab.universe.constellation.eventlog.application.port.in.RecordEventExecutionUseCase;
import lab.universe.constellation.eventlog.application.port.out.EventExecutionLogPort;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.*;
import org.slf4j.*;

public final class EventLogWriter implements RecordEventExecutionUseCase, AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(EventLogWriter.class);
    private final BlockingQueue<EventLogCommand> queue;
    private final EventExecutionLogPort port;
    private final EventLogMetrics metrics;
    private final int batchSize;
    private final long interval;
    private final long shutdownMillis;
    private final Thread worker;
    private volatile boolean accepting = true;
    private volatile boolean expired;
    private volatile int pending;

    public EventLogWriter(EventExecutionLogPort port, EventLogMetrics metrics, int capacity,
            int batchSize, Duration interval, Duration timeout) {
        this.port = port;
        this.metrics = metrics;
        this.queue = new ArrayBlockingQueue<>(capacity);
        this.batchSize = batchSize;
        this.interval = interval.toNanos();
        this.shutdownMillis = timeout.toMillis();
        worker = Thread.ofPlatform().daemon().name("eventlog-writer").start(this::consume);
    }

    @Override
    public synchronized void submit(EventLogCommand command) {
        if (!accepting || !queue.offer(command)) metrics.drop(1);
    }

    private void consume() {
        var batch = new ArrayList<EventLogCommand>();
        while (!expired && (accepting || !queue.isEmpty())) {
            try {
                var first = queue.poll(10, TimeUnit.MILLISECONDS);
                if (first == null) continue;
                batch.add(first);
                long deadline = System.nanoTime() + interval;
                while (batch.size() < batchSize) {
                    queue.drainTo(batch, batchSize - batch.size());
                    long remaining = deadline - System.nanoTime();
                    if (!accepting || remaining <= 0 || batch.size() == batchSize) break;
                    var next = queue.poll(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(10)), TimeUnit.NANOSECONDS);
                    if (next != null) batch.add(next);
                }
                pending = batch.size();
                port.saveBatch(batch);
                metrics.save(batch.size());
            } catch (InterruptedException ex) {
                metrics.drop(batch.size());
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException ex) {
                metrics.fail(batch.size());
                log.warn("Event batch rolled back: commands={}, type={}", batch.size(), ex.getClass().getName());
            } finally {
                batch.clear();
                pending = 0;
            }
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            accepting = false;
        }
        try {
            worker.join(shutdownMillis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        if (worker.isAlive()) {
            expired = true;
            worker.interrupt();
            var skipped = new ArrayList<EventLogCommand>();
            queue.drainTo(skipped);
            metrics.drop(skipped.size());
            log.warn("Event shutdown timed out: queued={}, inFlight={}", skipped.size(), pending);
        }
    }
}
