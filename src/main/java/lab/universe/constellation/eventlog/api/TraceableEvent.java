package lab.universe.constellation.eventlog.api;

import lab.universe.constellation.eventlog.domain.EventTrace;
import java.util.UUID;

public interface TraceableEvent {
    EventTrace trace();

    default UUID parentSpanId() {
        return null;
    }
}
