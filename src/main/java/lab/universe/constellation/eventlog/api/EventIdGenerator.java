package lab.universe.constellation.eventlog.api;

import lab.universe.constellation.eventlog.domain.EventServiceCode;
import java.util.UUID;

@FunctionalInterface
public interface EventIdGenerator {
    String generateId(EventServiceCode serviceCode);

    static EventIdGenerator uuid() {
        return code -> UUID.randomUUID().toString();
    }
}
