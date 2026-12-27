package lab.universe.constellation.eventlog.application.port.out;

import java.util.List;
import lab.universe.constellation.eventlog.application.command.EventLogCommand;

public interface EventExecutionLogPort {
    void saveBatch(List<EventLogCommand> commands);
}
