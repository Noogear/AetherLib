package com.aether.trigger.debug;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Zero-overhead live execution trace recorder with bounded ring buffer and filtered observer fan-out.
 * When no trace sessions are active, {@link #isAnyActive()}, {@link #isTracing(UUID)}, and {@link #record(Object)}
 * exit immediately on a single {@code volatile boolean} check.
 *
 * @param <K> optional domain filter key type (e.g., skill ID or quest ID)
 * @param <E> trace entry payload type
 */
public final class ExecutionTraceRecorder<K, E> {

    private record Subscription<K, E>(
            UUID observerId,
            @Nullable UUID targetId,
            @Nullable K keyFilter,
            Consumer<E> sink
    ) {}

    private volatile boolean active;
    private final ConcurrentHashMap<UUID, Subscription<K, E>> byObserver = new ConcurrentHashMap<>();
    private final Deque<E> ring;
    private final int ringCapacity;
    private final Function<E, UUID> targetExtractor;
    private final Function<E, @Nullable K> keyExtractor;

    public ExecutionTraceRecorder(Function<E, UUID> targetExtractor, Function<E, @Nullable K> keyExtractor) {
        this(128, targetExtractor, keyExtractor);
    }

    public ExecutionTraceRecorder(
            int ringCapacity,
            Function<E, UUID> targetExtractor,
            Function<E, @Nullable K> keyExtractor
    ) {
        this.ringCapacity = Math.max(16, ringCapacity);
        this.ring = new ArrayDeque<>(this.ringCapacity);
        this.targetExtractor = Objects.requireNonNull(targetExtractor, "targetExtractor");
        this.keyExtractor = Objects.requireNonNull(keyExtractor, "keyExtractor");
    }

    public boolean isAnyActive() {
        return active;
    }

    public boolean isTracing(UUID targetId) {
        if (!active) return false;
        for (Subscription<K, E> sub : byObserver.values()) {
            if (sub.targetId() == null || sub.targetId().equals(targetId)) {
                return true;
            }
        }
        return false;
    }

    public synchronized void subscribe(
            UUID observerId,
            @Nullable UUID targetId,
            @Nullable K keyFilter,
            Consumer<E> sink
    ) {
        Objects.requireNonNull(observerId, "observerId");
        Objects.requireNonNull(sink, "sink");
        byObserver.put(observerId, new Subscription<>(observerId, targetId, keyFilter, sink));
        active = true;
    }

    public synchronized boolean unsubscribe(UUID observerId) {
        boolean removed = byObserver.remove(observerId) != null;
        active = !byObserver.isEmpty();
        return removed;
    }

    public void record(E entry) {
        if (!active) return;
        synchronized (ring) {
            if (ring.size() >= ringCapacity) ring.pollFirst();
            ring.addLast(entry);
        }
        UUID entryTarget = targetExtractor.apply(entry);
        K entryKey = keyExtractor.apply(entry);
        for (Subscription<K, E> sub : byObserver.values()) {
            if (sub.targetId() != null && !sub.targetId().equals(entryTarget)) continue;
            if (sub.keyFilter() != null && !sub.keyFilter().equals(entryKey)) continue;
            sub.sink().accept(entry);
        }
    }

    public List<E> recent(int max) {
        if (max <= 0) return List.of();
        synchronized (ring) {
            List<E> out = new ArrayList<>(Math.min(max, ring.size()));
            var it = ring.descendingIterator();
            while (it.hasNext() && out.size() < max) {
                out.add(it.next());
            }
            return out;
        }
    }

    public synchronized void clearAll() {
        byObserver.clear();
        active = false;
        synchronized (ring) {
            ring.clear();
        }
    }
}
