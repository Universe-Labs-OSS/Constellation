package lab.universe.constellation.eventlog.application.port.in;

import lab.universe.constellation.eventlog.application.command.EventLogCommand;

public interface RecordEventExecutionUseCase {
    void submit(EventLogCommand command);
}
