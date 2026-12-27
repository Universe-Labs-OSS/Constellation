package lab.universe.constellation.eventlog.application.command;

import lab.universe.constellation.eventlog.domain.*;
import java.time.Instant;

public record PrepareEventTransactionCommand(EventTrace trace, EventServiceCode handler,
        String eventName, Instant startedAt) implements EventLogCommand {
    @Override
    public PrepareEventTransactionCommand transaction() {
        return this;
    }
}
