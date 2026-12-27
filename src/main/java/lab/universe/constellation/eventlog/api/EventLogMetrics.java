package lab.universe.constellation.eventlog.api;

import java.util.concurrent.atomic.LongAdder;

public final class EventLogMetrics {
    private final LongAdder dropped = new LongAdder();
    private final LongAdder failed = new LongAdder();
    private final LongAdder saved = new LongAdder();

    public void drop(long count) { dropped.add(count); }
    public void fail(long count) { failed.add(count); }
    public void save(long count) { saved.add(count); }
    public long droppedCommands() { return dropped.sum(); }
    public long failedCommands() { return failed.sum(); }
    public long savedCommands() { return saved.sum(); }
}
