package lab.universe.constellation.eventlog.domain;

import java.time.Instant;
import java.util.Objects;

public record EventTrace(EventId id, EventServiceCode origin, Instant originatedAt, int sequence) {
    public EventTrace {
        Objects.requireNonNull(id);
        Objects.requireNonNull(origin);
        Objects.requireNonNull(originatedAt);
        if (sequence < 1 || sequence > 99) {
            throw new IllegalArgumentException("Transaction sequence must be between 1 and 99");
        }
    }

    public EventTrace next() {
        return new EventTrace(id, origin, originatedAt, sequence + 1);
    }
}
