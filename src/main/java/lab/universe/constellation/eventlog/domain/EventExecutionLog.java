package lab.universe.constellation.eventlog.domain;

import java.time.Instant;
import java.util.UUID;

public record EventExecutionLog(int methodSequence, UUID spanId, UUID parentSpanId,
        String signature, Instant completedAt, long elapsedMs, EventFailureDetail failure) {
    public EventExecutionStatus status() {
        return failure == null ? EventExecutionStatus.SUCCESS : EventExecutionStatus.FAILED;
    }
}
