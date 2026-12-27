package lab.universe.constellation.eventlog.application.command;

import lab.universe.constellation.eventlog.domain.EventExecutionLog;

public record RecordEventExecutionCommand(PrepareEventTransactionCommand transaction,
        EventExecutionLog execution) implements EventLogCommand {}
