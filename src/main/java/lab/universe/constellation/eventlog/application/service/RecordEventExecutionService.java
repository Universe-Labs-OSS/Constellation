package lab.universe.constellation.eventlog.application.service;

import lab.universe.constellation.eventlog.api.*;
import lab.universe.constellation.eventlog.domain.*;
import lab.universe.constellation.eventlog.application.command.*;
import lab.universe.constellation.eventlog.application.port.in.RecordEventExecutionUseCase;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.*;

public final class RecordEventExecutionService {
    private static final Logger log = LoggerFactory.getLogger(RecordEventExecutionService.class);
    private final RecordEventExecutionUseCase writer;
    private final Clock clock;
    private final ErrorDetailProtector protector;
    private final EventLogMetrics metrics;

    public RecordEventExecutionService(RecordEventExecutionUseCase writer, Clock clock,
            ErrorDetailProtector protector, EventLogMetrics metrics) {
        this.writer = writer;
        this.clock = clock;
        this.protector = protector;
        this.metrics = metrics;
    }

    public record Invocation(PrepareEventTransactionCommand transaction, int sequence,
            UUID span, UUID parent, String signature, long startNanos) {}

    public Invocation begin(EventTrace trace, EventServiceCode service, String eventName,
            int sequence, UUID parent, String signature) {
        var transaction = new PrepareEventTransactionCommand(trace, service, limit(eventName, 150), clock.instant());
        writer.submit(transaction);
        return new Invocation(transaction, sequence, UUID.randomUUID(), parent, limit(signature, 500), System.nanoTime());
    }

    public void complete(Invocation call, Throwable error) {
        try {
            long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - call.startNanos());
            var execution = new EventExecutionLog(call.sequence(), call.span(), call.parent(), call.signature(),
                    clock.instant(), elapsed, error == null ? null : failure(error));
            writer.submit(new RecordEventExecutionCommand(call.transaction(), execution));
        } catch (RuntimeException ex) {
            metrics.drop(1);
            log.warn("Event completion skipped: {}", ex.getClass().getName());
        }
    }

    private EventFailureDetail failure(Throwable error) {
        String type = limit(error.getClass().getName(), 255);
        if (protector != null) {
            try {
                String message = error.getMessage();
                var stack = new StringBuilder();
                for (var frame : error.getStackTrace()) {
                    stack.append(frame).append('\n');
                    if (stack.length() >= 16384) break;
                }
                return new EventFailureDetail(type, message == null ? null : protector.protect(limit(message, 2048)),
                        protector.protect(limit(stack.toString(), 16384)));
            } catch (Exception ex) {
                log.warn("Omitting event error details: {}", ex.getClass().getName());
            }
        }
        return new EventFailureDetail(type, null, null);
    }

    private static String limit(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
