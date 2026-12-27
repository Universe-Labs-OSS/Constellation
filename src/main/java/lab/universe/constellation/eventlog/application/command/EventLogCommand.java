package lab.universe.constellation.eventlog.application.command;


public sealed interface EventLogCommand permits PrepareEventTransactionCommand, RecordEventExecutionCommand {
    PrepareEventTransactionCommand transaction();
}
