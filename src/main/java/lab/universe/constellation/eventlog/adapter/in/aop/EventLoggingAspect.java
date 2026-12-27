package lab.universe.constellation.eventlog.adapter.in.aop;

import lab.universe.constellation.eventlog.api.*;
import lab.universe.constellation.eventlog.domain.EventServiceCode;
import lab.universe.constellation.eventlog.application.service.RecordEventExecutionService;
import java.util.Arrays;
import java.util.concurrent.CompletionStage;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.*;
import org.springframework.core.annotation.Order;
import org.slf4j.*;

@Aspect
@Order(1)
public class EventLoggingAspect {
    private static final Logger log = LoggerFactory.getLogger(EventLoggingAspect.class);
    private final EventTraceContext context;
    private final EventInvocationTracker tracker = new EventInvocationTracker();
    private final RecordEventExecutionService service;
    private final EventLogMetrics metrics;

    public EventLoggingAspect(EventTraceContext context, RecordEventExecutionService service, EventLogMetrics metrics) {
        this.context = context;
        this.service = service;
        this.metrics = metrics;
    }

    @Around(value = "@annotation(tracked)", argNames = "point,tracked")
    public Object record(ProceedingJoinPoint point, EventTracked tracked) throws Throwable {
        var trace = context.find();
        if (trace.isEmpty()) return point.proceed();
        RecordEventExecutionService.Invocation call;
        try {
            String name = Arrays.stream(point.getArgs()).filter(TraceableEvent.class::isInstance)
                    .map(arg -> arg.getClass().getSimpleName()).findFirst().orElse(point.getSignature().getName());
            call = service.begin(trace.get(), new EventServiceCode(tracked.serviceCode()), name,
                    tracker.begin(trace.get()), context.spanId().orElse(null), point.getSignature().toLongString());
        } catch (RuntimeException ex) {
            metrics.drop(1);
            log.warn("Event invocation skipped: {}", ex.getClass().getName());
            return point.proceed();
        }
        try (var scope = context.enter(trace.get(), call.span())) {
            Object result;
            try {
                result = point.proceed();
            } catch (Throwable error) {
                service.complete(call, error);
                throw error;
            }
            if (result instanceof CompletionStage<?> stage) {
                try {
                    stage.whenComplete((value, failure) -> service.complete(call, failure));
                } catch (RuntimeException ex) {
                    metrics.drop(1);
                    log.warn("Event callback unavailable: {}", ex.getClass().getName());
                }
            } else {
                service.complete(call, null);
            }
            return result;
        }
    }
}
