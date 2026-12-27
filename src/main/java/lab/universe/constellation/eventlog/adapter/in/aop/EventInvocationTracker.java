package lab.universe.constellation.eventlog.adapter.in.aop;

import java.time.Duration;
import java.util.LinkedHashMap;

import lab.universe.constellation.eventlog.domain.EventTrace;

public final class EventInvocationTracker {
	private static final long TTL = Duration.ofMinutes(10).toNanos();
	private static final int CAPACITY = 100_000;
	private final LinkedHashMap<Key, Counter> counts = new LinkedHashMap<>(256, 0.75f, true);

	public synchronized int begin(EventTrace trace) {
		long now = System.nanoTime();
		while (!counts.isEmpty() && now - counts.firstEntry().getValue().lastAccess >= TTL) {
			counts.pollFirstEntry();
		}
		var key = new Key(trace.id().value(), trace.sequence());
		var counter = counts.computeIfAbsent(key, ignored -> new Counter());
		if (counts.size() > CAPACITY) {
			counts.pollFirstEntry();
		}
		counter.lastAccess = now;
		if (counter.sequence >= 99) {
			throw new IllegalStateException("Method sequence exceeded");
		}
		return ++counter.sequence;
	}

	private record Key(String id, int sequence) {
	}

	private static final class Counter {
		long lastAccess;
		int sequence;
	}
}
