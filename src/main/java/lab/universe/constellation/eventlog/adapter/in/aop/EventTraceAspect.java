package lab.universe.constellation.eventlog.adapter.in.aop;

import lab.universe.constellation.eventlog.api.*;
import lab.universe.constellation.eventlog.domain.*;
import java.time.Clock;
import java.util.Arrays;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.*;
import org.springframework.core.annotation.Order;
import org.slf4j.*;

@Aspect
@Order(0)
public class EventTraceAspect {
    private static final Logger log = LoggerFactory.getLogger(EventTraceAspect.class);
    private final EventTraceContext context;
    private final EventIdGenerator generator;
    private final Clock clock;
    private final EventLogMetrics metrics;

    public EventTraceAspect(EventTraceContext context, EventIdGenerator generator, Clock clock, EventLogMetrics metrics) {
        this.context = context;
        this.generator = generator;
        this.clock = clock;
        this.metrics = metrics;
    }

    @Around(value = "@annotation(tracked)", argNames = "point,tracked")
    public Object track(ProceedingJoinPoint point, EventTracked tracked) throws Throwable {
        EventTraceContext.Scope scope;
        try {
            var service = new EventServiceCode(tracked.serviceCode());
            var incoming = Arrays.stream(point.getArgs()).filter(TraceableEvent.class::isInstance)
                    .map(TraceableEvent.class::cast).findFirst();
            var trace = switch (tracked.propagation()) {
                case ORIGINAL -> original(service);
                case REQUIRED -> context.find().orElseGet(() -> original(service));
                case CURRENT -> incoming.map(TraceableEvent::trace).orElseThrow();
                case NEXT -> incoming.map(TraceableEvent::trace).orElseThrow().next();
            };
            var parent = context.spanId().orElseGet(() -> incoming.map(TraceableEvent::parentSpanId).orElse(null));
            scope = context.enter(trace, parent);
        } catch (RuntimeException ex) {
            metrics.drop(1);
            log.warn("Event trace skipped: {}", ex.getClass().getName());
            scope = context.enter(null, null);
        }
        try {
            return point.proceed();
        } finally {
            scope.close();
        }
    }

    private EventTrace original(EventServiceCode service) {
        return new EventTrace(new EventId(generator.generateId(service)), service, clock.instant(), 1);
    }
}
