package lab.universe.constellation.eventlog.api;

import lab.universe.constellation.eventlog.domain.EventTrace;
import java.util.Optional;
import java.util.UUID;

public final class EventTraceContext {
    private final ThreadLocal<Frame> frames = new ThreadLocal<>();

    public Optional<EventTrace> find() {
        return Optional.ofNullable(frames.get()).map(Frame::trace);
    }

    public EventTrace current() {
        return find().orElseThrow(() -> new IllegalStateException("No active event trace"));
    }

    public Optional<UUID> spanId() {
        return Optional.ofNullable(frames.get()).map(Frame::span);
    }

    public Scope enter(EventTrace trace, UUID span) {
        var previous = frames.get();
        frames.set(new Frame(trace, span));
        return () -> {
            if (previous == null) frames.remove();
            else frames.set(previous);
        };
    }

    private record Frame(EventTrace trace, UUID span) {}

    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
