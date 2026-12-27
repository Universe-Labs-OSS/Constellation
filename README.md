# Constellation

English · [한국어](./README.ko.md)

## 1. Overview

Constellation is a Spring Boot library that traces an event across method calls. For example, when an order triggers a shipping request, one event ID connects both steps. Each tracked call has its own span, so you can see which method called it, how long it took, and where it failed.

- Use UUID v4 IDs by default or supply your own generator.
- Track synchronous calls and the final outcome of a `CompletionStage`.
- Optionally write execution history in JDBC batches using your application’s `DataSource`. JPA is optional.

## 2. Add the library

After publication to Maven Central, use `implementation 'io.github.universe-labs-oss:constellation:0.0.1'` with `mavenCentral()` instead of the local JAR. [Apache License 2.0](LICENSE) · [Release guide (Korean)](docs/maven-central.md)

The examples use Java 21 and Spring Boot 4.2.1 with Gradle dependency management. Build the library JAR from the repository root.

```sh
./gradlew jar
```

Copy `build/libs/Constellation-0.0.1.jar` into the consuming application’s `libs/` directory. The JAR does not bundle dependencies. Add these entries to the application’s `build.gradle` (Groovy).

```groovy
dependencies {
    implementation files('libs/Constellation-0.0.1.jar')
    implementation 'org.springframework.boot:spring-boot-starter-aspectj'
    implementation 'org.springframework:spring-jdbc'
}
```

Keep Spring AOP enabled. To have Spring Boot configure a connection pool for JDBC logging, replace `spring-jdbc` with `org.springframework.boot:spring-boot-starter-jdbc` and add your database driver, such as `runtimeOnly 'org.postgresql:postgresql'`. If your application already provides a `DataSource` and driver, reuse them.

## 3. Usage

### Enable tracing

Tracing and JDBC storage are both disabled by default. To try tracing without a database, add the following to `application.yml`.

```yaml
constellation:
  eventlog:
    enabled: true
```

### Trace an order from publisher to listener

Place the following classes in a package scanned by Spring. Call `orderService.create(42L)` from another bean. Spring AOP intercepts calls through the proxy, so calls within the same object bypass tracing. Service codes must contain exactly four uppercase English letters.

```java
import lab.universe.constellation.eventlog.api.EventPublished;
import lab.universe.constellation.eventlog.api.EventTraceContext;
import lab.universe.constellation.eventlog.api.EventTracked;
import lab.universe.constellation.eventlog.api.TraceableEvent;
import lab.universe.constellation.eventlog.domain.EventTrace;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.UUID;

import static lab.universe.constellation.eventlog.api.EventTracePropagation.*;

record OrderCreated(long orderId, EventTrace trace, UUID parentSpanId)
        implements TraceableEvent {}

@Service
class OrderService {
    private final EventTraceContext traces;
    private final ApplicationEventPublisher events;

    OrderService(EventTraceContext traces, ApplicationEventPublisher events) {
        this.traces = traces;
        this.events = events;
    }

    @EventPublished
    @EventTracked(serviceCode = "ORDR", propagation = ORIGINAL)
    public void create(long orderId) {
        events.publishEvent(new OrderCreated(
                orderId, traces.current(), traces.spanId().orElse(null)));
    }
}

@Service
class ShippingListener {
    private final EventTraceContext traces;

    ShippingListener(EventTraceContext traces) {
        this.traces = traces;
    }

    @EventListener
    @EventTracked(serviceCode = "SHIP", propagation = NEXT)
    public void receive(OrderCreated order) {
        EventTrace current = traces.current();
        System.out.printf("order=%d event=%s step=%02d%n",
                order.orderId(), current.id().value(), current.sequence());
    }
}
```

The order starts at step `01`. The listener prints `order=42 event=<uuid> step=02` with the same event ID. Spring publishes the event. `@EventPublished` marks the sender for local debug logging.

| Propagation | How the trace is selected |
| --- | --- |
| `ORIGINAL` | Generate a new ID and start at step 01. |
| `REQUIRED` (default) | Reuse the active trace or start a new one. |
| `CURRENT` | Reuse the trace from the first `TraceableEvent` argument. |
| `NEXT` | Keep the ID from that argument and increment its step by one, up to 99. |

### Customize event IDs

Register an `EventIdGenerator` bean in a configuration class to replace the default UUID generator. Return a unique, nonblank string of at most 128 characters.

```java
import lab.universe.constellation.eventlog.api.EventIdGenerator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.util.UUID;

@Configuration
class EventIdConfig {
    @Bean
    EventIdGenerator eventIdGenerator() {
        return service -> service.value() + "-" + UUID.randomUUID();
    }
}
```

### Store execution history with JDBC

Apply the matching SQL script once in the target schema. Constellation does not create tables automatically.

[PostgreSQL](./src/main/resources/eventlog/sql/postgresql.sql) · [MySQL 8.4](./src/main/resources/eventlog/sql/mysql.sql) · [H2](./src/main/resources/eventlog/sql/h2.sql)

With one configured `DataSource`, replace the earlier YAML with the following. The last four values are the defaults.

```yaml
constellation:
  eventlog:
    enabled: true
    jdbc:
      enabled: true
      batch-size: 500
      flush-interval: 100ms
      queue-capacity: 10000
      shutdown-timeout: 10s
```

Set `jdbc.data-source-bean` to select a specific bean and `jdbc.schema` to override the default schema under `constellation.eventlog`. After the batch flushes, use the ID printed by the listener to inspect the call chain.

```sql
SELECT sequence_number, method_sequence_number, service_code,
       execution_status, elapsed_ms, span_id, parent_span_id
FROM trz_method_log
WHERE org_event_id = '<event-id>'
ORDER BY sequence_number, method_sequence_number;
```

Writes run asynchronously in a separate transaction. A full queue, process termination, or a failed batch can cause gaps. Monitor `EventLogMetrics` for saved, dropped, and failed commands. Only the first failure per event ID gets an error detail row. Exception messages and stacks are omitted unless an `ErrorDetailProtector` bean protects them successfully.

### Inspect local events

Activate the `local` profile and set this logger to `DEBUG` to see send and receive logs without JDBC. Masking uses field names, so keep secrets out of free-form strings.

```yaml
logging:
  level:
    lab.universe.constellation.eventlog.adapter.in.aop.EventCallLoggingAspect: DEBUG
```

[Design and verification notes (Korean)](./docs/eventlog-design.md)
