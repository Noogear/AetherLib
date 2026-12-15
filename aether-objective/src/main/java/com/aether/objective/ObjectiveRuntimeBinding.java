package com.aether.objective;

import com.aether.trigger.builtin.RepetitiveChannel;
import com.aether.trigger.builtin.SpatialRegionChannel;
import com.aether.trigger.bus.PlayerInterestIndex;
import com.aether.trigger.bus.TriggerBus;
import com.aether.trigger.bus.TriggerSignal;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Unified trigger-bus, spatial-region, and PAPI-polling subscription driver shared across
 * Achievements, Challenges, and Quests.
 */
public final class ObjectiveRuntimeBinding implements AutoCloseable {
    private static final Set<String> REPETITIVE_KEYS = Set.of("world", "x", "y", "z");

    public record SpatialRegistration(String objectiveId, String triggerId, Map<String, Object> params) {
        public SpatialRegistration {
            Objects.requireNonNull(objectiveId, "objectiveId");
            Objects.requireNonNull(triggerId, "triggerId");
            params = params == null ? Map.of() : Map.copyOf(params);
        }
    }

    private final Plugin host;
    private final TriggerBus bus;
    private final @Nullable SpatialRegionChannel spatialChannel;
    private final PlayerInterestIndex interestIndex;
    private final Consumer<TriggerSignal> signalHandler;
    private final Consumer<Player> papiEvaluator;

    private final Map<String, TriggerBus.Subscription> triggerSubs = new HashMap<>();
    private final List<TriggerBus.Subscription> spatialSubs = new ArrayList<>();
    private List<SpatialRegistration> activeSpatialSpecs = List.of();
    private @Nullable TriggerBus.Subscription papiSub;
    private volatile boolean closed;

    public ObjectiveRuntimeBinding(
            Plugin host,
            TriggerBus bus,
            @Nullable SpatialRegionChannel spatialChannel,
            PlayerInterestIndex interestIndex,
            Consumer<TriggerSignal> signalHandler,
            Consumer<Player> papiEvaluator
    ) {
        this.host = Objects.requireNonNull(host, "host");
        this.bus = Objects.requireNonNull(bus, "bus");
        this.spatialChannel = spatialChannel;
        this.interestIndex = Objects.requireNonNull(interestIndex, "interestIndex");
        this.signalHandler = Objects.requireNonNull(signalHandler, "signalHandler");
        this.papiEvaluator = Objects.requireNonNull(papiEvaluator, "papiEvaluator");
    }

    /**
     * Atomically updates spatial registrations, trigger-bus subscriptions, and PAPI polling.
     * Rolls back spatial & newly-added trigger subscriptions if any registration fails.
     */
    public synchronized void reconfigure(
            Set<String> triggerIds,
            List<SpatialRegistration> spatialRegistrations,
            boolean papiActive
    ) {
        if (closed) throw new IllegalStateException("ObjectiveRuntimeBinding is closed");
        List<SpatialRegistration> nextSpatial = spatialRegistrations == null ? List.of() : List.copyOf(spatialRegistrations);
        List<SpatialRegistration> prevSpatial = this.activeSpatialSpecs;

        // 1. Replace spatial registrations atomically (rollback to prevSpatial on error)
        clearSpatial();
        try {
            registerSpatial(nextSpatial);
        } catch (RuntimeException error) {
            clearSpatial();
            registerSpatial(prevSpatial);
            throw error;
        }

        // 2. Subscribe newly needed triggers (rollback both new triggers and spatial on error)
        var added = new HashMap<String, TriggerBus.Subscription>();
        try {
            for (String trigger : triggerIds) {
                if (InteractiveTriggerChannel.isInteractive(trigger)) continue;
                if (!triggerSubs.containsKey(trigger)) {
                    added.put(trigger, bus.subscribe(host, trigger, EventPriority.MONITOR, true,
                            null, interestIndex, signalHandler));
                }
            }
        } catch (RuntimeException error) {
            added.values().forEach(TriggerBus.Subscription::close);
            clearSpatial();
            registerSpatial(prevSpatial);
            throw error;
        }

        this.activeSpatialSpecs = nextSpatial;
        triggerSubs.putAll(added);
        triggerSubs.entrySet().removeIf(entry -> {
            if (triggerIds.contains(entry.getKey())) return false;
            entry.getValue().close();
            return true;
        });

        // 3. Sync PAPI repetitive subscription
        syncPapi(papiActive);
    }

    public synchronized void syncPapi(boolean papiActive) {
        if (closed) return;
        if (papiActive && papiSub == null) {
            papiSub = bus.subscribe(host, RepetitiveChannel.PLAYER, EventPriority.MONITOR, true,
                    REPETITIVE_KEYS, interestIndex, signal -> {
                        if (!closed && signal.actor() != null) {
                            papiEvaluator.accept(signal.actor());
                        }
                    });
        } else if (!papiActive && papiSub != null) {
            papiSub.close();
            papiSub = null;
        }
    }

    /** Marks a player's interest bitset for {@code triggerId}, including {@code repetitive:player} for PAPI objectives. */
    public static void markInterest(BitSet bits, TriggerBus bus, String triggerId) {
        if (InteractiveTriggerChannel.isInteractive(triggerId)) return;
        bits.set(bus.slotOf(triggerId));
        if (PapiObjective.ID.equals(triggerId)) {
            bits.set(bus.slotOf(RepetitiveChannel.PLAYER));
        }
    }

    private void registerSpatial(List<SpatialRegistration> specs) {
        if (spatialChannel == null || specs.isEmpty()) return;
        for (SpatialRegistration spec : specs) {
            spatialSubs.add(spatialChannel.register(spec.objectiveId(), spec.triggerId(), spec.params()));
        }
    }

    private void clearSpatial() {
        spatialSubs.forEach(TriggerBus.Subscription::close);
        spatialSubs.clear();
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        if (papiSub != null) {
            papiSub.close();
            papiSub = null;
        }
        clearSpatial();
        activeSpatialSpecs = List.of();
        triggerSubs.values().forEach(TriggerBus.Subscription::close);
        triggerSubs.clear();
    }
}
