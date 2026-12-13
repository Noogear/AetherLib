package com.aether.trigger.debug;

import com.aether.trigger.bus.TriggerSignal;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Multi-watcher real-time trigger probe with a single volatile short-circuit when idle.
 */
public final class TriggerDebugger {
    public static final UUID CONSOLE = new UUID(0L, 0L);

    public record Observation(String triggerId, String stage, TriggerSignal signal) {}

    private record Watcher(
            UUID watcherId,
            @Nullable UUID targetPlayer,
            String trigger,
            boolean wildcard,
            @Nullable Consumer<Observation> observationSink,
            @Nullable Consumer<String> lineSink
    ) {}

    private final CopyOnWriteArrayList<Watcher> watchers = new CopyOnWriteArrayList<>();
    private volatile boolean active;

    public boolean isActive() {
        return active;
    }

    public synchronized void watch(UUID watcherId, @Nullable UUID targetPlayer, String trigger, Consumer<String> lineSink) {
        Objects.requireNonNull(watcherId, "watcherId");
        Objects.requireNonNull(trigger, "trigger");
        Objects.requireNonNull(lineSink, "lineSink");
        String normalized = trigger.trim();
        watchers.removeIf(w -> w.watcherId.equals(watcherId));
        watchers.add(new Watcher(watcherId, targetPlayer, normalized, "*".equals(normalized), null, lineSink));
        active = true;
    }

    public synchronized void watchObservations(UUID watcherId, @Nullable UUID targetPlayer, String trigger,
                                               Consumer<Observation> sink) {
        Objects.requireNonNull(watcherId, "watcherId");
        Objects.requireNonNull(trigger, "trigger");
        Objects.requireNonNull(sink, "sink");
        String normalized = trigger.trim();
        watchers.removeIf(w -> w.watcherId.equals(watcherId));
        watchers.add(new Watcher(watcherId, targetPlayer, normalized, "*".equals(normalized), sink, null));
        active = true;
    }

    public void watch(UUID player, String trigger, Consumer<Observation> sink) {
        watchObservations(player, player, trigger, sink);
    }

    public synchronized boolean unwatch(UUID watcherId) {
        boolean removed = watchers.removeIf(w -> w.watcherId.equals(watcherId));
        active = !watchers.isEmpty();
        return removed;
    }

    public synchronized void stop() {
        watchers.clear();
        active = false;
    }

    public void observe(TriggerSignal signal, String stage) {
        if (!active) return;
        UUID actorId = signal.actor() != null ? signal.actor().getUniqueId() : null;
        String triggerId = signal.triggerId();
        TriggerSignal snapshot = null;
        String formatted = null;
        for (Watcher watcher : watchers) {
            if (watcher.targetPlayer != null && !watcher.targetPlayer.equals(actorId)) continue;
            if (!watcher.wildcard && !watcher.trigger.equals(triggerId)) continue;
            if (snapshot == null) snapshot = signal.snapshot();
            if (watcher.observationSink != null) {
                watcher.observationSink.accept(new Observation(triggerId, stage, snapshot));
            }
            if (watcher.lineSink != null) {
                if (formatted == null) formatted = format(triggerId, stage, snapshot);
                watcher.lineSink.accept(formatted);
            }
        }
    }

    private static String format(String triggerId, String stage, TriggerSignal signal) {
        String actorName = signal.actor() != null ? signal.actor().getName() : "<none>";
        return "[" + stage + "] " + triggerId + " actor=" + actorName
                + " amount=" + signal.amount() + " facts=" + signal.variables();
    }
}
