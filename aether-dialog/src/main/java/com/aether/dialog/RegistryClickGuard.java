package com.aether.dialog;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public final class RegistryClickGuard {
    private static final int PRUNE_THRESHOLD = 4096;
    private record Entry(long start, AtomicBoolean inFlight) {}
    private final long interval;
    private final ConcurrentHashMap<UUID, Entry> entries = new ConcurrentHashMap<>();

    public RegistryClickGuard() {
        this(Duration.ofMillis(250));
    }

    public RegistryClickGuard(Duration cooldown) {
        this.interval = Math.max(0L, cooldown.toNanos());
    }

    public Runnable acquire(UUID player, long now) {
        if (entries.size() >= PRUNE_THRESHOLD) {
            entries.entrySet().removeIf(e -> !e.getValue().inFlight().get() && now - e.getValue().start() >= interval);
        }
        var next = new Entry(now, new AtomicBoolean(true));
        var found = entries.compute(player, (_, old) -> old == null
                || !old.inFlight().get() && now - old.start() >= interval ? next : old);
        return found == next ? () -> next.inFlight().set(false) : null;
    }

    public void forget(UUID player) { entries.remove(player); }
}
