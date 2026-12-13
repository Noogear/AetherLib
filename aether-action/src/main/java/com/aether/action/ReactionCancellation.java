package com.aether.action;

import com.aether.runtime.TypedKey;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Thread-safe cooperative cancellation token for reaction plans and scheduled delay continuations.
 * Cancelling immediately aborts and releases any tracked Folia {@link ScheduledTask} handles.
 */
public final class ReactionCancellation implements AutoCloseable {
    public static final TypedKey<ReactionCancellation> KEY = TypedKey.of("reaction.cancellation", ReactionCancellation.class);

    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final Object lock = new Object();
    private @Nullable List<ScheduledTask> tasks;

    public boolean isCancelled() {
        return cancelled.get();
    }

    public static boolean isCancelled(@Nullable EvalContext context) {
        if (context == null) return false;
        var token = context.attachment(KEY);
        return token != null && token.isCancelled();
    }

    static boolean cancelled(EvalContext context) {
        return isCancelled(context);
    }

    public void track(@Nullable ScheduledTask task) {
        if (task == null) return;
        boolean cancelNow;
        synchronized (lock) {
            if (cancelled.get()) {
                cancelNow = true;
            } else {
                if (tasks == null) tasks = new ArrayList<>(2);
                tasks.add(task);
                cancelNow = false;
            }
        }
        if (cancelNow) {
            task.cancel();
        }
    }

    void untrack(@Nullable ScheduledTask task) {
        if (task == null) return;
        synchronized (lock) {
            if (tasks != null) {
                tasks.remove(task);
            }
        }
    }

    public void cancel() {
        List<ScheduledTask> toCancel;
        synchronized (lock) {
            if (!cancelled.compareAndSet(false, true)) return;
            toCancel = tasks;
            tasks = null;
        }
        if (toCancel != null) {
            for (ScheduledTask task : toCancel) {
                task.cancel();
            }
        }
    }

    @Override
    public void close() {
        cancel();
    }

    /**
     * Thread-safe owner-indexed registry of tagged {@link ReactionCancellation} handles.
     */
    public static final class Registry {
        private final ConcurrentHashMap<UUID, ConcurrentHashMap<String, ReactionCancellation>> entries = new ConcurrentHashMap<>();

        public ReactionCancellation register(UUID owner, String tag, ReactionCancellation token) {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(tag, "tag");
            Objects.requireNonNull(token, "token");
            var map = entries.computeIfAbsent(owner, _ -> new ConcurrentHashMap<>());
            ReactionCancellation previous = map.put(tag, token);
            if (previous != null && previous != token) {
                previous.cancel();
            }
            return token;
        }

        public void cancel(UUID owner, String tag) {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(tag, "tag");
            var map = entries.get(owner);
            if (map == null) return;
            ReactionCancellation removed = map.remove(tag);
            if (removed != null) {
                removed.cancel();
            }
            if (map.isEmpty()) {
                entries.remove(owner, map);
            }
        }

        public void cancelAll(UUID owner) {
            Objects.requireNonNull(owner, "owner");
            var map = entries.remove(owner);
            if (map == null) return;
            for (ReactionCancellation token : map.values()) {
                token.cancel();
            }
        }

        public void remove(UUID owner, String tag, ReactionCancellation token) {
            Objects.requireNonNull(owner, "owner");
            Objects.requireNonNull(tag, "tag");
            Objects.requireNonNull(token, "token");
            var map = entries.get(owner);
            if (map == null) return;
            map.remove(tag, token);
            if (map.isEmpty()) {
                entries.remove(owner, map);
            }
        }
    }
}
