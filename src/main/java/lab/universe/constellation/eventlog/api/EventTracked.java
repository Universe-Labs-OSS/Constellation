package lab.universe.constellation.eventlog.api;

import java.lang.annotation.*;

@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface EventTracked {
    String serviceCode();
    EventTracePropagation propagation() default EventTracePropagation.REQUIRED;
}
