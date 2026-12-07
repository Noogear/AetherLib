package com.aether.loop;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

public final class GroupBackoffScheduler<K, G, P> {
    private final TickWheel wheel = new TickWheel();
    private final Map<K, Retry<K, G, P>> pending = new HashMap<>();
    private final Map<G, Set<K>> groups = new HashMap<>();
    private List<Retry<K, G, P>> due;

    public synchronized @Nullable P schedule(K key, @Nullable G group, long delaySteps, P payload,
                                               BiConsumer<K, P> onRetry) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(payload);
        Objects.requireNonNull(onRetry);
        P previous = cancel(key);
        Retry<K, G, P> retry = new Retry<>(key, group, payload, onRetry);
        pending.put(key, retry);
        if (group != null) {
            groups.computeIfAbsent(group, ignored -> new LinkedHashSet<>()).add(key);
        }
        retry.handle = wheel.schedule(() -> {
            if (pending.get(key) == retry) {
                remove(key);
                if (due == null) due = new ArrayList<>();
                due.add(retry);
            }
        }, delaySteps);
        return previous;
    }

    public synchronized @Nullable P cancel(K key) {
        Retry<K, G, P> retry = remove(key);
        if (retry == null) {
            return null;
        }
        retry.handle.cancel();
        return retry.payload;
    }

    private @Nullable Retry<K, G, P> remove(K key) {
        Retry<K, G, P> retry = pending.remove(key);
        if (retry != null && retry.group != null) {
            Set<K> members = groups.get(retry.group);
            members.remove(key);
            if (members.isEmpty()) {
                groups.remove(retry.group);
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
            if (members == null) {
                return 0;
            }
            waking = new ArrayList<>(members.size());
            for (K key : members) {
                Retry<K, G, P> retry = pending.remove(key);
                if (retry != null) {
                    retry.handle.cancel();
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
        List<Retry<K, G, P>> ready;
        synchronized (this) {
            wheel.advanceOneTick(null);
            ready = due;
            due = null;
        }
        if (ready == null) {
            return 0;
        }
        for (Retry<K, G, P> retry : ready) {
            try {
                retry.callback.accept(retry.key, retry.payload);
            } catch (Throwable error) {
                if (errorHandler != null) errorHandler.accept(error);
            }
        }
        return ready.size();
    }

    public synchronized boolean contains(K key) {
        return pending.containsKey(key);
    }

    public synchronized int pendingCount() {
        return pending.size();
    }

    public synchronized Collection<P> snapshotPayloads() {
        return pending.values().stream().map(retry -> retry.payload).toList();
    }

    public synchronized void clear() {
        pending.clear();
        groups.clear();
        wheel.clear();
    }

    private static final class Retry<K, G, P> {
        final K key;
        final G group;
        final P payload;
        final BiConsumer<K, P> callback;
        TickWheel.TimerHandle handle;

        Retry(K key, G group, P payload, BiConsumer<K, P> callback) {
            this.key = key;
            this.group = group;
            this.payload = payload;
            this.callback = callback;
        }
    }
}
