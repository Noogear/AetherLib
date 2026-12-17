package com.aether.trigger.bus;

import com.aether.trigger.debug.TriggerDebugger;
import org.bukkit.Bukkit;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.aether.trigger.bus.TriggerChannelRegistry.Channel;
import static com.aether.trigger.bus.TriggerChannelRegistry.Route;
import static com.aether.trigger.bus.TriggerChannelRegistry.Subscriber;

/**
 * Pooled, depth-guarded, Folia region-aware signal dispatch engine extracted from {@link TriggerBus}.
 */
final class TriggerSignalDispatcher {

    private static final int POOL_CAPACITY = 2;

    static final class DispatchState implements SignalSink {
        private final MutableSignal[] pool = {new MutableSignal(), new MutableSignal()};
        int poolDepth;
        int depth;

        @Nullable TriggerSignalDispatcher activeDispatcher;
        @Nullable Route activeRoute;
        @Nullable Object activeEvent;
        @Nullable Cancellable activeCancellable;

        MutableSignal borrow() {
            int idx = poolDepth++;
            return idx < POOL_CAPACITY ? pool[idx] : new MutableSignal();
        }

        void release(MutableSignal signal) {
            signal.reset();
            poolDepth--;
        }

        @Override
        public void emit(@Nullable Player actor, @Nullable LivingEntity target, double amount, int slotIndex) {
            TriggerSignalDispatcher disp = activeDispatcher;
            Route route = activeRoute;
            if (disp == null || route == null) return;
            if (!Double.isFinite(amount) || amount < 0.0) {
                throw new IllegalArgumentException("Signal amount must be nonnegative and finite");
            }
            Subscriber[] targets = route.targets();
            if (targets.length == 0) return;
            if (actor != null && !disp.debugger.isActive() && route.allIndexed() && !anyInterested(targets, actor.getUniqueId(), route.slot())) {
                return;
            }
            if (depth >= TriggerBus.MAX_DEPTH) {
                disp.warnDepth(route.id());
                return;
            }
            MutableSignal signal = borrow();
            try {
                signal.bind(route.id(), route.slot(), actor, target, amount, activeEvent, route.source().extractor(),
                        slotIndex, disp.host, disp.contextBridge, activeCancellable, null, null, null);
                if (actor != null && Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(actor)) {
                    if (disp.host == null) return;
                    FrozenSignal frozen = signal.materialize(route.referencedKeys(), (byte) (depth + 1));
                    actor.getScheduler().run(disp.host, _ -> {
                        DispatchState remote = STATE_LOCAL.get();
                        disp.notifySubscribers(targets, route.slot(), frozen, remote, frozen.depth());
                    }, null);
                    return;
                }
                disp.notifySubscribers(targets, route.slot(), signal, this, depth + 1);
            } finally {
                release(signal);
            }
        }
    }

    static final ThreadLocal<DispatchState> STATE_LOCAL = ThreadLocal.withInitial(DispatchState::new);

    private final @Nullable Plugin host;
    private final TriggerDebugger debugger;
    volatile @Nullable TriggerBus.ContextBridge contextBridge;

    TriggerSignalDispatcher(@Nullable Plugin host, TriggerDebugger debugger) {
        this.host = host;
        this.debugger = debugger;
    }

    void dispatchPooled(String id, Channel channel, Subscriber[] targets, @Nullable Player actor,
                        @Nullable LivingEntity target, double amount, @Nullable Object payload,
                        @Nullable FactExtractor<?> extractor, @Nullable Map<String, String> vars) {
        DispatchState state = STATE_LOCAL.get();
        if (state.depth >= TriggerBus.MAX_DEPTH) {
            warnDepth(id);
            return;
        }
        MutableSignal signal = state.borrow();
        try {
            signal.bind(id, channel.slot, actor, target, amount, payload, extractor, -1,
                    host, contextBridge, null, vars, null, null);
            if (actor != null && Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(actor)) {
                if (host == null) return;
                FrozenSignal frozen = signal.materialize(channel.referencedKeys, (byte) (state.depth + 1));
                actor.getScheduler().run(host, _ -> notifySubscribers(targets, channel.slot, frozen, STATE_LOCAL.get(), frozen.depth()), null);
                return;
            }
            notifySubscribers(targets, channel.slot, signal, state, state.depth + 1);
        } finally {
            state.release(signal);
        }
    }

    void dispatchExternal(Subscriber[] targets, int slot, boolean allIndexed,
                          @Nullable Set<String> referencedKeys, TriggerSignal signal,
                          @Nullable EventMutation mutation) {
        Player actor = signal.actor();
        if (actor != null && !debugger.isActive() && allIndexed && !anyInterested(targets, actor.getUniqueId(), slot)) {
            return;
        }
        DispatchState state = STATE_LOCAL.get();
        int currentDepth = signal instanceof FrozenSignal frozen ? Math.max(state.depth, frozen.depth()) : state.depth;
        if (currentDepth >= TriggerBus.MAX_DEPTH) {
            warnDepth(signal.triggerId());
            return;
        }
        TriggerSignal effective = signal instanceof FrozenSignal frozen
                ? frozen.withDispatchContext(slot, host, contextBridge, mutation)
                : signal;
        if (actor != null && Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(actor)) {
            if (host == null) return;
            TriggerSignal snap = effective.snapshot(referencedKeys);
            FrozenSignal hopped = snap instanceof FrozenSignal frozen
                    ? frozen.withDepth((byte) (currentDepth + 1))
                    : ((MutableSignal) snap).materialize(referencedKeys, (byte) (currentDepth + 1));
            actor.getScheduler().run(host, _ -> notifySubscribers(targets, slot, hopped, STATE_LOCAL.get(), hopped.depth()), null);
            return;
        }
        notifySubscribers(targets, slot, effective, state, currentDepth + 1);
    }

    void notifySubscribers(Subscriber[] targets, int slot, TriggerSignal signal, DispatchState state, int depth) {
        if (depth > TriggerBus.MAX_DEPTH) {
            warnDepth(signal.triggerId());
            return;
        }
        int previousDepth = state.depth;
        state.depth = Math.max(previousDepth, depth);
        boolean debugging = debugger.isActive();
        UUID actorId = !debugging && signal.actor() != null ? signal.actor().getUniqueId() : null;
        try {
            if (debugging) debugger.observe(signal, "signal");
            for (Subscriber sub : targets) {
                if (actorId != null && sub.interest() != null && !sub.interest().isInterested(actorId, slot)) continue;
                try {
                    sub.callback().accept(signal);
                } catch (RuntimeException error) {
                    report(signal.triggerId(), error);
                }
            }
        } finally {
            state.depth = previousDepth;
        }
    }

    static boolean anyInterested(Subscriber[] targets, UUID actorId, int slot) {
        for (Subscriber sub : targets) {
            PlayerInterestIndex interest = sub.interest();
            if (interest == null || interest.isInterested(actorId, slot)) return true;
        }
        return false;
    }

    void warnDepth(String id) {
        if (host != null) host.getSLF4JLogger().warn("Trigger chain exceeded maximum depth at {}", id);
    }

    void report(String id, RuntimeException error) {
        if (host != null) host.getSLF4JLogger().warn("Trigger {} failed", id, error);
    }
}
