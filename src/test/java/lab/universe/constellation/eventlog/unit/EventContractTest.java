package lab.universe.constellation.eventlog.unit;

import lab.universe.constellation.eventlog.adapter.in.aop.*;
import lab.universe.constellation.eventlog.api.*;
import lab.universe.constellation.eventlog.domain.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.*;

public class EventContractTest {
    public record Account(String apiKey, String label) {}

    @Test
    void masksFieldsAndLimitsUnsafePayloads() {
        var formatter = new EventLogValueFormatter();
        var value = formatter.format(Map.of("access.Token", "secret-value", "a", new Account("raw", "safe")));
        assertThat(value).contains("safe", "[MASKED]").doesNotContain("secret-value", "raw");
        assertThat(formatter.format("x".repeat(600))).hasSize(500);
        assertThat(formatter.format(Collections.nCopies(11, "x"))).contains("1 more");
        var cycle = new ArrayList<Object>();
        cycle.add(cycle);
        assertThat(formatter.format(cycle)).contains("<ArrayList>");
        assertThat(formatter.formatThrowable(new RuntimeException("private"))).doesNotContain("private");
    }

    @Test
    void validatesIdAndBothSequenceBoundaries() {
        assertThatIllegalArgumentException().isThrownBy(() -> new EventId(" "));
        assertThatIllegalArgumentException().isThrownBy(() -> new EventId("x".repeat(129)));
        assertThatIllegalArgumentException().isThrownBy(() -> new EventServiceCode("xyz"));
        var trace = new EventTrace(new EventId("a:00"), new EventServiceCode("TEST"), Instant.now(), 99);
        assertThatIllegalArgumentException().isThrownBy(trace::next);
        var tracker = new EventInvocationTracker();
        for (int i = 1; i <= 99; i++) assertThat(tracker.begin(trace)).isEqualTo(i);
        assertThatIllegalStateException().isThrownBy(() -> tracker.begin(trace));
    }

    @Test
    void restoresParentAfterDisabledFrame() {
        var context = new EventTraceContext();
        var trace = new EventTrace(new EventId("x"), new EventServiceCode("TEST"), Instant.now(), 1);
        try (var outer = context.enter(trace, UUID.randomUUID())) {
            try (var ignored = context.enter(null, null)) {
                assertThat(context.find()).isEmpty();
            }
            assertThat(context.current()).isSameAs(trace);
        }
        assertThatIllegalStateException().isThrownBy(context::current);
    }
}
