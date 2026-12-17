package com.aether.trigger.bus;

import com.aether.action.EvalContext;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.trigger.debug.TriggerDebugger;
import com.aether.trigger.meta.TriggerType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

import static com.aether.trigger.bus.TriggerChannelRegistry.Channel;
import static com.aether.trigger.bus.TriggerChannelRegistry.EMPTY_SOURCES;
import static com.aether.trigger.bus.TriggerChannelRegistry.EMPTY_SUBSCRIBERS;
import static com.aether.trigger.bus.TriggerChannelRegistry.Source;
import static com.aether.trigger.bus.TriggerChannelRegistry.Subscriber;
import static com.aether.trigger.bus.TriggerChannelRegistry.applySubscribers;

/**
 * Demand-driven trigger event bus coordinating {@link TriggerChannelRegistry},
 * {@link TriggerEventBinder}, and {@link TriggerSignalDispatcher}.
 */
public final class TriggerBus implements AutoCloseable {
    public static final int MAX_DEPTH = 16;

    @FunctionalInterface
    interface EventBinder {
        Subscription bind(EventKey key, Consumer<Event> callback);
    }

    @FunctionalInterface
    public interface Subscription extends AutoCloseable {
        @Override
        void close();
    }

    public interface ContextBridge {
        @Nullable String resolveStateString(@Nullable Player actor, String key);
        @Nullable Object resolveStateRaw(@Nullable Player actor, String key);
        double resolveStateNumber(@Nullable Player actor, String key);
        @Nullable Boolean resolveStateFlag(@Nullable Player actor, String key);
        @Nullable String resolveNamespaceString(EvalContext context, String token);
        @Nullable Object resolveNamespaceRaw(EvalContext context, String token);
        @Nullable String resolveTargetString(@Nullable Plugin plugin, LivingEntity target, String subject);
        @Nullable Object resolveTargetRaw(@Nullable Plugin plugin, LivingEntity target, String subject);
        double resolveTargetNumeric(@Nullable Plugin plugin, LivingEntity target, String subject);
        @Nullable Boolean resolveTargetBool(@Nullable Plugin plugin, LivingEntity target, String subject);
    }

    public record EventOptions(EventPriority priority, boolean ignoreCancelled) {
        public static final EventOptions MONITOR = new EventOptions(EventPriority.MONITOR, true);
        public EventOptions { Objects.requireNonNull(priority, "priority"); }
    }

    record EventKey(Class<? extends Event> type, EventOptions options) {}

    private final @Nullable AetherServiceHub hub;
    private final TriggerDebugger debugger = new TriggerDebugger();
    private final TriggerChannelRegistry registry = new TriggerChannelRegistry();
    private final TriggerSignalDispatcher dispatcher;
    private final TriggerEventBinder eventBinder;
    private boolean closed;

    public TriggerBus(AetherServiceHub hub, Plugin host) {
        this(hub, host, (key, callback) -> {
            Listener listener = new Listener() {};
            host.getServer().getPluginManager().registerEvent(key.type(), listener, key.options().priority(),
                    (_, event) -> callback.accept(event), host, key.options().ignoreCancelled());
            return () -> HandlerList.unregisterAll(listener);
        });
    }

    TriggerBus(@Nullable AetherServiceHub hub, @Nullable Plugin host, EventBinder binder) {
        this.hub = hub;
        this.dispatcher = new TriggerSignalDispatcher(host, debugger);
        this.eventBinder = new TriggerEventBinder(binder, dispatcher);
    }

    public void contextBridge(@Nullable ContextBridge bridge) { dispatcher.contextBridge = bridge; }
    public TriggerDebugger debugger() { return debugger; }

    public int slotOf(String id) {
        validateId(id);
        Channel existing = registry.get(id);
        if (existing != null) return existing.slot;
        synchronized (this) {
            return registry.getOrCreate(id).slot;
        }
    }

    public static void validateId(String id) {
        if (id == null || id.length() > 96) throw new IllegalArgumentException("Invalid trigger ID: " + id);
        boolean namespace = false;
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '.' || c == '-' || (namespace && c == '/')) continue;
            if (c == ':' && !namespace && i > 0 && i < id.length() - 1) { namespace = true; continue; }
            throw new IllegalArgumentException("Invalid trigger ID: " + id);
        }
        if (!namespace) throw new IllegalArgumentException("Invalid trigger ID: " + id);
    }

    public TriggerChannelRegistrar registrar(@Nullable Plugin owner) {
        String ownerName = owner == null ? null : owner.getName().toLowerCase(Locale.ROOT);
        return new TriggerChannelRegistrar() {
            @Override public Subscription declare(String id) {
                return scoped(owner, registerSource(id, ownerName, null, null, false));
            }
            @Override public Subscription register(TriggerType type) {
                Objects.requireNonNull(type, "type");
                TriggerType owned = type.withOwner(ownerName);
                return scoped(owner, registerSource(owned.idString(), owned.ownerPlugin(), owned, null, false));
            }
            @Override @SuppressWarnings("unchecked")
            public <E extends Event> Subscription register(TriggerType type, Class<E> eventType,
                                                           EventAdapter<E> adapter, FactExtractor<? super E> extractor) {
                Objects.requireNonNull(type, "type");
                TriggerType owned = type.withOwner(ownerName);
                Source source = new Source(Objects.requireNonNull(eventType),
                        (EventAdapter<Object>) (EventAdapter<?>) Objects.requireNonNull(adapter),
                        (FactExtractor<Object>) Objects.requireNonNull(extractor), null);
                return scoped(owner, registerSource(owned.idString(), owned.ownerPlugin(), owned, source, false));
            }
            @Override @SuppressWarnings("unchecked")
            public <E extends Event> Subscription register(String id, Class<E> eventType,
                                                           EventAdapter<E> adapter, FactExtractor<? super E> extractor) {
                Source source = new Source(Objects.requireNonNull(eventType),
                        (EventAdapter<Object>) (EventAdapter<?>) Objects.requireNonNull(adapter),
                        (FactExtractor<Object>) Objects.requireNonNull(extractor), null);
                return scoped(owner, registerSource(id, ownerName, null, source, false));
            }
            @Override @SuppressWarnings("unchecked")
            public <E extends Event> Subscription attach(String id, Class<E> eventType,
                                                         EventAdapter<E> adapter, FactExtractor<? super E> extractor) {
                Source source = new Source(Objects.requireNonNull(eventType),
                        (EventAdapter<Object>) (EventAdapter<?>) Objects.requireNonNull(adapter),
                        (FactExtractor<Object>) Objects.requireNonNull(extractor), null);
                return scoped(owner, registerSource(id, ownerName, null, source, true));
            }
            @Override public <E extends Event> Subscription register(String id, Class<E> type,
                                                                     Function<? super E, TriggerSignal> capture) {
                Objects.requireNonNull(type, "type");
                Objects.requireNonNull(capture, "capture");
                Source source = new Source(type, null, null, event -> capture.apply(type.cast(event)));
                return scoped(owner, registerSource(id, ownerName, null, source, false));
            }
        };
    }

    @SuppressWarnings("unchecked")
    synchronized <E extends Event> Subscription registerChannel(String id, Class<E> eventType,
                                                                EventAdapter<E> adapter, FactExtractor<? super E> extractor) {
        Source source = new Source(Objects.requireNonNull(eventType),
                (EventAdapter<Object>) (EventAdapter<?>) Objects.requireNonNull(adapter),
                (FactExtractor<Object>) Objects.requireNonNull(extractor), null);
        return registerSource(id, null, null, source, false);
    }

    synchronized Subscription registerChannel(String id, @Nullable Class<? extends Event> type,
                                              @Nullable Function<Event, TriggerSignal> capture) {
        Source source = type == null ? null : new Source(type, null, null, Objects.requireNonNull(capture));
        return registerSource(id, null, null, source, false);
    }

    private synchronized Subscription registerSource(String id, @Nullable String ownerPlugin,
                                                     @Nullable TriggerType triggerType, @Nullable Source source, boolean additional) {
        validateId(id);
        ensureOpen();
        Channel channel = registry.getOrCreate(id);
        if (additional) {
            if (!channel.declared) throw new IllegalStateException("Cannot attach source to undeclared trigger: " + id);
        } else if (channel.declared) {
            throw new IllegalArgumentException("Trigger already registered: " + id);
        }
        channel.declared = true;
        if (!additional && ownerPlugin != null) channel.ownerPlugin = ownerPlugin;
        if (triggerType != null) channel.triggerType = triggerType;
        if (source != null) {
            Source[] before = channel.sources;
            Source[] after = Arrays.copyOf(before, before.length + 1);
            after[before.length] = source;
            channel.sources = after;
            try {
                for (Subscriber sub : channel.targets) {
                    eventBinder.updateRoute(id, channel.slot, source, sub.options(), channel.targets);
                }
            } catch (RuntimeException error) {
                removeSource(id, channel, source, !additional);
                throw error;
            }
        }
        registry.syncRegistryEntry(id, channel);
        return () -> {
            synchronized (this) {
                if (registry.get(id) == channel) removeSource(id, channel, source, !additional);
            }
        };
    }

    private void removeSource(String id, Channel channel, @Nullable Source source, boolean undeclare) {
        if (source != null) {
            Source[] before = channel.sources;
            Source[] after = Arrays.stream(before).filter(e -> e != source).toArray(Source[]::new);
            if (after.length != before.length) {
                channel.sources = after;
                for (Subscriber sub : channel.targets) {
                    eventBinder.updateRoute(id, channel.slot, source, sub.options(), EMPTY_SUBSCRIBERS);
                }
            }
        }
        if (undeclare) {
            for (Source remaining : channel.sources) {
                for (Subscriber sub : channel.targets) {
                    eventBinder.updateRoute(id, channel.slot, remaining, sub.options(), EMPTY_SUBSCRIBERS);
                }
            }
            channel.sources = EMPTY_SOURCES;
            channel.declared = false;
            channel.triggerType = null;
            registry.syncRegistryEntry(id, channel);
        }
    }

    public synchronized boolean isRegistered(String id) { return registry.isDeclared(id); }
    public synchronized Map<String, Integer> demands() { return registry.demands(); }
    public synchronized @Nullable TriggerType triggerType(String id) { return registry.triggerType(id); }
    public synchronized Map<String, TriggerType> triggerTypes() { return registry.triggerTypes(); }

    public Subscription subscribe(@Nullable Plugin owner, String id, Consumer<TriggerSignal> callback) {
        return subscribe(owner, id, EventOptions.MONITOR, null, null, callback);
    }

    public Subscription subscribe(@Nullable Plugin owner, String id, EventOptions options, Consumer<TriggerSignal> callback) {
        return subscribe(owner, id, options, null, null, callback);
    }

    public Subscription subscribe(@Nullable Plugin owner, String id, EventPriority priority, boolean ignoreCancelled,
                                  @Nullable Set<String> referencedKeys, @Nullable PlayerInterestIndex interest,
                                  Consumer<TriggerSignal> callback) {
        return subscribe(owner, id, new EventOptions(priority, ignoreCancelled), referencedKeys, interest, callback);
    }

    public Subscription subscribe(@Nullable Plugin owner, String id, EventOptions options,
                                  @Nullable Set<String> referencedKeys, @Nullable PlayerInterestIndex interest,
                                  Consumer<TriggerSignal> callback) {
        return scoped(owner, subscribeInternal(id, options, referencedKeys, interest, callback));
    }

    Subscription subscribe(String id, Consumer<TriggerSignal> callback) {
        return subscribeInternal(id, EventOptions.MONITOR, null, null, callback);
    }

    Subscription subscribe(String id, EventOptions options, Consumer<TriggerSignal> callback) {
        return subscribeInternal(id, options, null, null, callback);
    }

    synchronized Subscription subscribeInternal(String id, EventOptions options, @Nullable Set<String> referencedKeys,
                                                @Nullable PlayerInterestIndex interest, Consumer<TriggerSignal> callback) {
        validateId(id);
        ensureOpen();
        Set<String> copiedKeys = referencedKeys == null ? null : Set.copyOf(referencedKeys);
        var subscriber = new Subscriber(Objects.requireNonNull(options), copiedKeys, interest, Objects.requireNonNull(callback));
        Channel channel = registry.getOrCreate(id);
        Subscriber[] before = channel.targets;
        Subscriber[] after = Arrays.copyOf(before, before.length + 1);
        after[before.length] = subscriber;
        for (Source source : channel.sources) {
            eventBinder.updateRoute(id, channel.slot, source, options, after);
        }
        applySubscribers(channel, after);
        return () -> unsubscribe(id, channel, subscriber);
    }

    private synchronized void unsubscribe(String id, Channel channel, Subscriber subscriber) {
        if (registry.get(id) != channel) return;
        Subscriber[] before = channel.targets;
        Subscriber[] after = Arrays.stream(before).filter(e -> e != subscriber).toArray(Subscriber[]::new);
        if (before.length == after.length) return;
        applySubscribers(channel, after);
        for (Source source : channel.sources) {
            eventBinder.updateRoute(id, channel.slot, source, subscriber.options(), after);
        }
    }

    public synchronized Subscription watchDemand(String id, Consumer<Boolean> listener) {
        validateId(id);
        ensureOpen();
        Objects.requireNonNull(listener, "listener");
        Channel channel = registry.getOrCreate(id);
        if (channel.demandWatchers == null) channel.demandWatchers = new ArrayList<>(1);
        channel.demandWatchers.add(listener);
        if (channel.targets.length > 0) listener.accept(Boolean.TRUE);
        return () -> {
            synchronized (this) {
                if (channel.demandWatchers != null) channel.demandWatchers.remove(listener);
            }
        };
    }

    private Subscription scoped(@Nullable Plugin owner, Subscription handle) {
        if (owner == null || hub == null) return handle;
        class ScopedSubscription implements Subscription {
            @Override public void close() {
                try { handle.close(); } finally { hub.forget(owner, this); }
            }
        }
        try { return hub.track(owner, new ScopedSubscription()); }
        catch (RuntimeException error) { handle.close(); throw error; }
    }

    public int demand(String id) {
        Channel channel = registry.get(id);
        return channel == null ? 0 : channel.targets.length;
    }

    public int demand(int slot) { return registry.demandBySlot(slot); }

    public void publish(String id, @Nullable Player actor, Map<String, String> vars, double amount) {
        Channel channel = registry.get(id);
        if (channel == null || channel.targets.length == 0) return;
        if (!Double.isFinite(amount) || amount < 0.0) throw new IllegalArgumentException("Signal amount must be nonnegative and finite");
        if (actor != null && !debugger.isActive() && channel.allIndexed
                && !TriggerSignalDispatcher.anyInterested(channel.targets, actor.getUniqueId(), channel.slot)) return;
        dispatcher.dispatchPooled(id, channel, channel.targets, actor, null, amount, null, null, vars);
    }

    public <E> void publish(String id, @Nullable Player actor, @Nullable LivingEntity target, double amount,
                            @Nullable E payload, FactExtractor<? super E> extractor) {
        Channel channel = registry.get(id);
        if (channel == null || channel.targets.length == 0) return;
        if (!Double.isFinite(amount) || amount < 0.0) throw new IllegalArgumentException("Signal amount must be nonnegative and finite");
        if (actor != null && !debugger.isActive() && channel.allIndexed
                && !TriggerSignalDispatcher.anyInterested(channel.targets, actor.getUniqueId(), channel.slot)) return;
        dispatcher.dispatchPooled(id, channel, channel.targets, actor, target, amount, payload, extractor, null);
    }

    public void publish(TriggerSignal signal) {
        Channel channel = registry.get(signal.triggerId());
        if (channel == null || channel.targets.length == 0) return;
        dispatcher.dispatchExternal(channel.targets, channel.slot, channel.allIndexed, channel.referencedKeys, signal, null);
    }

    private void ensureOpen() { if (closed) throw new IllegalStateException("Trigger bus is closed"); }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        debugger.stop();
        registry.notifyClosedAndClear();
        eventBinder.closeAll();
    }
}
