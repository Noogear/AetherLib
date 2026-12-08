package com.aether.loop;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

public final class GroupBackoffScheduler<K, G, P> {
    private final PriorityQueue<Retry<K, G, P>> queue = new PriorityQueue<>(Comparator.comparingLong(r -> r.dueStep));
    private final Map<K, Retry<K, G, P>> pending = new HashMap<>();
    private final Map<G, Set<K>> groups = new HashMap<>();
    private long currentStep;

    public synchronized @Nullable P schedule(K key, @Nullable G group, long delaySteps, P payload,
                                             BiConsumer<K, P> onRetry) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(payload);
        Objects.requireNonNull(onRetry);
        P previous = cancel(key);
        long due = currentStep + Math.max(1L, delaySteps);
        Retry<K, G, P> retry = new Retry<>(key, group, payload, onRetry, due);
        pending.put(key, retry);
        if (group != null) {
            groups.computeIfAbsent(group, _ -> new LinkedHashSet<>()).add(key);
        }
        queue.offer(retry);
        return previous;
    }

    public synchronized @Nullable P cancel(K key) {
        Retry<K, G, P> retry = remove(key);
        if (retry == null) return null;
        retry.cancelled = true;
        return retry.payload;
    }

    private @Nullable Retry<K, G, P> remove(K key) {
        Retry<K, G, P> retry = pending.remove(key);
        if (retry != null && retry.group != null) {
            Set<K> members = groups.get(retry.group);
            if (members != null) {
                members.remove(key);
                if (members.isEmpty()) groups.remove(retry.group);
            }
        }
        return retry;
    }

    public int wakeGroup(G group, BiConsumer<K, P> onWake) {
        return wakeGroup(group, onWake, null);
    }

    public int wakeGroup(G group, BiConsumer<K, P> onWake, @Nullable Consumer<Throwable> errorHandler) {
        List<Retry<K, G, P>> waking;
        synchronized (this) {
            Set<K> members = groups.remove(group);
            if (members == null) return 0;
            waking = new ArrayList<>(members.size());
            for (K key : members) {
                Retry<K, G, P> retry = pending.remove(key);
                if (retry != null) {
                    retry.cancelled = true;
                    waking.add(retry);
                }
            }
        }
        for (Retry<K, G, P> retry : waking) {
            try {
                onWake.accept(retry.key, retry.payload);
            } catch (Throwable error) {
                if (errorHandler != null) errorHandler.accept(error);
            }
        }
        return waking.size();
    }

    public int advanceOneTick(@Nullable Consumer<Throwable> errorHandler) {
        List<Retry<K, G, P>> ready = null;
        synchronized (this) {
            currentStep++;
            while (!queue.isEmpty() && queue.peek().dueStep <= currentStep) {
                Retry<K, G, P> retry = queue.poll();
                if (!retry.cancelled && pending.get(retry.key) == retry) {
                    remove(retry.key);
                    if (ready == null) ready = new ArrayList<>();
                    ready.add(retry);
                }
            }
        }
        if (ready == null) return 0;
        for (Retry<K, G, P> retry : ready) {
            try {
                retry.callback.accept(retry.key, retry.payload);
            } catch (Throwable error) {
                if (errorHandler != null) errorHandler.accept(error);
            }
        }
        return ready.size();
    }

    public synchronized boolean contains(K key) { return pending.containsKey(key); }
    public synchronized int pendingCount() { return pending.size(); }

    public synchronized Collection<P> snapshotPayloads() {
        List<P> out = new ArrayList<>(pending.size());
        for (Retry<K, G, P> r : pending.values()) out.add(r.payload);
        return List.copyOf(out);
    }

    public synchronized void clear() {
        pending.clear();
        groups.clear();
        queue.clear();
    }

    private static final class Retry<K, G, P> {
        final K key;
        final @Nullable G group;
        final P payload;
        final BiConsumer<K, P> callback;
        final long dueStep;
        boolean cancelled;

        Retry(K key, @Nullable G group, P payload, BiConsumer<K, P> callback, long dueStep) {
            this.key = key;
            this.group = group;
            this.payload = payload;
            this.callback = callback;
            this.dueStep = dueStep;
        }
    }
}
