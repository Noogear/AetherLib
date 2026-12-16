package com.aether.trigger.bus;

import com.aether.action.EvalContext;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.trigger.debug.TriggerDebugger;
import com.aether.trigger.meta.TriggerType;
import org.bukkit.Bukkit;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;

public final class TriggerBus implements AutoCloseable {
    public static final int MAX_DEPTH = 16;
    private static final int POOL_CAPACITY = 2;

    @FunctionalInterface
    interface EventBinder {
        Subscription bind(EventKey key, Consumer<Event> callback);
    }

    @FunctionalInterface
    public interface Subscription extends AutoCloseable {
        @Override
        void close();
    }

    /** Bridge injected by {@code TriggerService} so {@link MutableSignal} resolves variables without wrapper objects. */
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

        public EventOptions {
            Objects.requireNonNull(priority, "priority");
        }
    }

    record EventKey(Class<? extends Event> type, EventOptions options) {}

    private record Subscriber(
            EventOptions options,
            @Nullable Set<String> referencedKeys,
            @Nullable PlayerInterestIndex interest,
            Consumer<TriggerSignal> callback
    ) {}

    private record Source(
            Class<? extends Event> type,
            @Nullable EventAdapter<Object> adapter,
            @Nullable FactExtractor<Object> extractor,
            @Nullable Function<Event, TriggerSignal> legacyCapture
    ) {}

    private record Route(
            String id,
            int slot,
            Source source,
            Subscriber[] targets,
            boolean allIndexed,
            @Nullable Set<String> referencedKeys
    ) {}

    private static final Subscriber[] EMPTY_SUBSCRIBERS = new Subscriber[0];
    private static final Source[] EMPTY_SOURCES = new Source[0];
    private static final Route[] EMPTY_ROUTES = new Route[0];

    private static final ThreadLocal<DispatchState> STATE_LOCAL = ThreadLocal.withInitial(DispatchState::new);
    private final @Nullable AetherServiceHub hub;
    private final @Nullable Plugin host;
    private final EventBinder binder;
    private final TriggerDebugger debugger = new TriggerDebugger();
    private final ConcurrentHashMap<String, Channel> channels = new ConcurrentHashMap<>();
    private final Map<EventKey, EventBinding> eventBindings = new HashMap<>();
    private volatile Channel[] channelsBySlot = new Channel[64];
    private volatile @Nullable ContextBridge contextBridge;
    private int nextSlot;
    private boolean closed;

    private static final class Channel {
        final int slot;
        boolean declared;
        @Nullable String ownerPlugin;
        @Nullable TriggerType triggerType;
        volatile Source[] sources = EMPTY_SOURCES;
        volatile Subscriber[] targets = EMPTY_SUBSCRIBERS;
        volatile boolean allIndexed;
        volatile @Nullable Set<String> referencedKeys;
        @Nullable List<Consumer<Boolean>> demandWatchers;

        Channel(int slot) {
            this.slot = slot;
        }
    }

    private static final class DispatchState implements SignalSink {
        private final MutableSignal[] pool = {new MutableSignal(), new MutableSignal()};
        int poolDepth;
        int depth;

        // Active frame while EventAdapter.adapt(...) executes; saved/restored for nested event dispatches.
        @Nullable TriggerBus activeBus;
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
            TriggerBus bus = activeBus;
            Route route = activeRoute;
            if (bus == null || route == null) return;
            if (!Double.isFinite(amount) || amount < 0.0) {
                throw new IllegalArgumentException("Signal amount must be nonnegative and finite");
            }
            Subscriber[] targets = route.targets;
            if (targets.length == 0) return;
            if (actor != null && !bus.debugger.isActive() && route.allIndexed && !anyInterested(targets, actor.getUniqueId(), route.slot)) {
                return;
            }
            if (depth >= MAX_DEPTH) {
                bus.warnDepth(route.id);
                return;
            }
            MutableSignal signal = borrow();
            try {
                signal.bind(route.id, route.slot, actor, target, amount, activeEvent, route.source.extractor,
                        slotIndex, bus.host, bus.contextBridge, activeCancellable, null, null, null);
                if (actor != null && Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(actor)) {
                    if (bus.host == null) return;
                    FrozenSignal frozen = signal.materialize(route.referencedKeys, (byte) (depth + 1));
                    actor.getScheduler().run(bus.host, _ -> {
                        DispatchState remote = STATE_LOCAL.get();
                        bus.notifySubscribers(targets, route.slot, frozen, remote, frozen.depth());
                    }, null);
                    return;
                }
                bus.notifySubscribers(targets, route.slot, signal, this, depth + 1);
            } finally {
                release(signal);
            }
        }
    }

    private final class EventBinding {
        private volatile Route[] routes = EMPTY_ROUTES;
        private final Subscription listener;

        private EventBinding(EventKey key) {
            boolean allowMutation = key.options().priority() != EventPriority.MONITOR;
            boolean ignoreCancelled = key.options().ignoreCancelled();
            Class<? extends Event> eventType = key.type();
            listener = binder.bind(key, event -> {
                if (!eventType.isInstance(event)) return;
                Cancellable cancellable = event instanceof Cancellable c ? c : null;
                if (ignoreCancelled && cancellable != null && cancellable.isCancelled()) return;
                Cancellable mutable = allowMutation && cancellable != null && !event.isAsynchronous() ? cancellable : null;
                Route[] current = routes;
                DispatchState state = STATE_LOCAL.get();
                for (int i = 0; i < current.length; i++) {
                    Route route = current[i];
                    Source source = route.source;
                    if (source.adapter != null) {
                        TriggerBus prevBus = state.activeBus;
                        Route prevRoute = state.activeRoute;
                        Object prevEvent = state.activeEvent;
                        Cancellable prevCancel = state.activeCancellable;
                        state.activeBus = TriggerBus.this;
                        state.activeRoute = route;
                        state.activeEvent = event;
                        state.activeCancellable = mutable;
                        try {
                            source.adapter.adapt(event, state);
                        } catch (RuntimeException error) {
                            report(route.id, error);
                        } finally {
                            state.activeBus = prevBus;
                            state.activeRoute = prevRoute;
                            state.activeEvent = prevEvent;
                            state.activeCancellable = prevCancel;
                        }
                    } else if (source.legacyCapture != null) {
                        EventMutation mutation = null;
                        try {
                            TriggerSignal signal = source.legacyCapture.apply(event);
                            if (signal == null) continue;
                            if (mutable != null) {
                                mutation = new EventMutation(mutable);
                            }
                            dispatchExternal(route.targets, route.slot, route.allIndexed, route.referencedKeys, signal, mutation);
                        } catch (RuntimeException error) {
                            report(route.id, error);
                        } finally {
                            if (mutation != null) mutation.expire();
                        }
                    }
                }
            });
        }
    }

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
        this.host = host;
        this.binder = binder;
    }

    public void contextBridge(@Nullable ContextBridge bridge) {
        this.contextBridge = bridge;
    }

    public TriggerDebugger debugger() {
        return debugger;
    }

    public int slotOf(String id) {
        validateId(id);
        Channel existing = channels.get(id);
        if (existing != null) return existing.slot;
        synchronized (this) {
            return getOrCreateChannel(id).slot;
        }
    }

    private Channel getOrCreateChannel(String id) {
        Channel existing = channels.get(id);
        if (existing != null) return existing;
        int slot = nextSlot++;
        Channel created = new Channel(slot);
        Channel[] table = channelsBySlot;
        if (slot >= table.length) {
            table = Arrays.copyOf(table, table.length << 1);
        }
        table[slot] = created;
        channelsBySlot = table;
        channels.put(id, created);
        return created;
    }

    public static void validateId(String id) {
        if (id == null || id.length() > 96) throw new IllegalArgumentException("Invalid trigger ID: " + id);
        boolean namespace = false;
        for (int index = 0; index < id.length(); index++) {
            char character = id.charAt(index);
            if (character >= 'a' && character <= 'z' || character >= '0' && character <= '9'
                    || character == '_' || character == '.' || character == '-' || namespace && character == '/') {
                continue;
            }
            if (character == ':' && !namespace && index > 0 && index < id.length() - 1) {
                namespace = true;
                continue;
            }
            throw new IllegalArgumentException("Invalid trigger ID: " + id);
        }
        if (!namespace) throw new IllegalArgumentException("Invalid trigger ID: " + id);
    }

    public TriggerChannelRegistrar registrar(@Nullable Plugin owner) {
        String ownerName = owner == null ? null : owner.getName().toLowerCase(java.util.Locale.ROOT);
        return new TriggerChannelRegistrar() {
            @Override
            public Subscription declare(String id) {
                return scoped(owner, registerSource(id, ownerName, null, null, false));
            }

            @Override
            public Subscription register(TriggerType type) {
                Objects.requireNonNull(type, "type");
                TriggerType owned = type.withOwner(ownerName);
                return scoped(owner, registerSource(owned.idString(), owned.ownerPlugin(), owned, null, false));
            }

            @Override
            @SuppressWarnings("unchecked")
            public <E extends Event> Subscription register(TriggerType type, Class<E> eventType,
                                                           EventAdapter<E> adapter, FactExtractor<? super E> extractor) {
                Objects.requireNonNull(type, "type");
                Objects.requireNonNull(eventType, "eventType");
                Objects.requireNonNull(adapter, "adapter");
                Objects.requireNonNull(extractor, "extractor");
                TriggerType owned = type.withOwner(ownerName);
                Source source = new Source(eventType, (EventAdapter<Object>) (EventAdapter<?>) adapter, (FactExtractor<Object>) extractor, null);
                return scoped(owner, registerSource(owned.idString(), owned.ownerPlugin(), owned, source, false));
            }

            @Override
            @SuppressWarnings("unchecked")
            public <E extends Event> Subscription register(String id, Class<E> eventType,
                                                           EventAdapter<E> adapter, FactExtractor<? super E> extractor) {
                Objects.requireNonNull(eventType, "eventType");
                Objects.requireNonNull(adapter, "adapter");
                Objects.requireNonNull(extractor, "extractor");
                Source source = new Source(eventType, (EventAdapter<Object>) (EventAdapter<?>) adapter, (FactExtractor<Object>) extractor, null);
                return scoped(owner, registerSource(id, ownerName, null, source, false));
            }

            @Override
            @SuppressWarnings("unchecked")
            public <E extends Event> Subscription attach(String id, Class<E> eventType,
                                                         EventAdapter<E> adapter, FactExtractor<? super E> extractor) {
                Objects.requireNonNull(eventType, "eventType");
                Objects.requireNonNull(adapter, "adapter");
                Objects.requireNonNull(extractor, "extractor");
                Source source = new Source(eventType, (EventAdapter<Object>) (EventAdapter<?>) adapter, (FactExtractor<Object>) extractor, null);
                return scoped(owner, registerSource(id, ownerName, null, source, true));
            }

            @Override
            public <E extends Event> Subscription register(String id, Class<E> type,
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

    private synchronized Subscription registerSource(
            String id,
            @Nullable String ownerPlugin,
            @Nullable TriggerType triggerType,
            @Nullable Source source,
            boolean additional
    ) {
        validateId(id);
        ensureOpen();
        Channel channel = getOrCreateChannel(id);
        if (additional) {
            if (!channel.declared) {
                throw new IllegalStateException("Cannot attach source to undeclared trigger: " + id);
            }
        } else if (channel.declared) {
            throw new IllegalArgumentException("Trigger already registered: " + id);
        }
        channel.declared = true;
        if (!additional && ownerPlugin != null) {
            channel.ownerPlugin = ownerPlugin;
        }
        if (triggerType != null) {
            channel.triggerType = triggerType;
        }
        if (source != null) {
            Source[] before = channel.sources;
            Source[] after = Arrays.copyOf(before, before.length + 1);
            after[before.length] = source;
            channel.sources = after;
            try {
                for (Subscriber subscriber : channel.targets) {
                    updateRoute(id, channel.slot, source, subscriber.options(), channel.targets);
                }
            } catch (RuntimeException error) {
                removeSource(id, channel, source, !additional);
                throw error;
            }
        }
        return () -> {
            synchronized (this) {
                if (channels.get(id) == channel) {
                    removeSource(id, channel, source, !additional);
                }
            }
        };
    }

    private void removeSource(String id, Channel channel, @Nullable Source source, boolean undeclare) {
        if (source != null) {
            Source[] before = channel.sources;
            Source[] after = Arrays.stream(before).filter(entry -> entry != source).toArray(Source[]::new);
            if (after.length != before.length) {
                channel.sources = after;
                for (Subscriber subscriber : channel.targets) {
                    updateRoute(id, channel.slot, source, subscriber.options(), EMPTY_SUBSCRIBERS);
                }
            }
        }
        if (undeclare) {
            for (Source remaining : channel.sources) {
                for (Subscriber subscriber : channel.targets) {
                    updateRoute(id, channel.slot, remaining, subscriber.options(), EMPTY_SUBSCRIBERS);
                }
            }
            channel.sources = EMPTY_SOURCES;
            channel.declared = false;
            channel.triggerType = null;
        }
    }

    public synchronized boolean isRegistered(String id) {
        var channel = channels.get(id);
        return channel != null && channel.declared;
    }

    public synchronized Map<String, Integer> demands() {
        var result = new TreeMap<String, Integer>();
        channels.forEach((id, channel) -> {
            if (channel.declared) result.put(id, channel.targets.length);
        });
        return Collections.unmodifiableMap(result);
    }

    public synchronized @Nullable TriggerType triggerType(String id) {
        var channel = channels.get(id);
        if (channel == null || !channel.declared) return null;
        return resolveTriggerType(id, channel);
    }

    public synchronized Map<String, TriggerType> triggerTypes() {
        var result = new TreeMap<String, TriggerType>();
        channels.forEach((id, channel) -> {
            if (!channel.declared) return;
            result.put(id, resolveTriggerType(id, channel));
        });
        return Collections.unmodifiableMap(result);
    }

    private TriggerType resolveTriggerType(String id, Channel channel) {
        var factKeys = new java.util.LinkedHashSet<String>();
        for (Source source : channel.sources) {
            if (source.extractor() != null) {
                factKeys.addAll(source.extractor().keys());
            }
        }
        return channel.triggerType != null
                ? channel.triggerType.withMergedFacts(factKeys)
                : TriggerType.derive(id, channel.ownerPlugin, factKeys);
    }

    public Subscription subscribe(@Nullable Plugin owner, String id, Consumer<TriggerSignal> callback) {
        return subscribe(owner, id, EventOptions.MONITOR, null, null, callback);
    }

    public Subscription subscribe(@Nullable Plugin owner, String id, EventOptions options, Consumer<TriggerSignal> callback) {
        return subscribe(owner, id, options, null, null, callback);
    }

    public Subscription subscribe(
            @Nullable Plugin owner,
            String id,
            EventPriority priority,
            boolean ignoreCancelled,
            @Nullable Set<String> referencedKeys,
            @Nullable PlayerInterestIndex interest,
            Consumer<TriggerSignal> callback
    ) {
        return subscribe(owner, id, new EventOptions(priority, ignoreCancelled), referencedKeys, interest, callback);
    }

    public Subscription subscribe(
            @Nullable Plugin owner,
            String id,
            EventOptions options,
            @Nullable Set<String> referencedKeys,
            @Nullable PlayerInterestIndex interest,
            Consumer<TriggerSignal> callback
    ) {
        return scoped(owner, subscribeInternal(id, options, referencedKeys, interest, callback));
    }

    Subscription subscribe(String id, Consumer<TriggerSignal> callback) {
        return subscribeInternal(id, EventOptions.MONITOR, null, null, callback);
    }

    Subscription subscribe(String id, EventOptions options, Consumer<TriggerSignal> callback) {
        return subscribeInternal(id, options, null, null, callback);
    }

    synchronized Subscription subscribeInternal(
            String id,
            EventOptions options,
            @Nullable Set<String> referencedKeys,
            @Nullable PlayerInterestIndex interest,
            Consumer<TriggerSignal> callback
    ) {
        validateId(id);
        ensureOpen();
        Set<String> copiedKeys = referencedKeys == null ? null : Set.copyOf(referencedKeys);
        var subscriber = new Subscriber(Objects.requireNonNull(options, "options"), copiedKeys, interest,
                Objects.requireNonNull(callback, "callback"));
        var channel = getOrCreateChannel(id);
        var before = channel.targets;
        var after = Arrays.copyOf(before, before.length + 1);
        after[before.length] = subscriber;
        for (Source source : channel.sources) {
            updateRoute(id, channel.slot, source, options, after);
        }
        applyChannelSubscribers(channel, after);
        return () -> unsubscribe(id, channel, subscriber);
    }

    private synchronized void unsubscribe(String id, Channel channel, Subscriber subscriber) {
        if (channels.get(id) != channel) return;
        var before = channel.targets;
        var after = Arrays.stream(before).filter(entry -> entry != subscriber).toArray(Subscriber[]::new);
        if (before.length == after.length) return;
        applyChannelSubscribers(channel, after);
        for (Source source : channel.sources) {
            updateRoute(id, channel.slot, source, subscriber.options(), after);
        }
    }

    /** Registers a callback fired when a trigger channel's demand toggles between 0 and positive. */
    public synchronized Subscription watchDemand(String id, Consumer<Boolean> listener) {
        validateId(id);
        ensureOpen();
        Objects.requireNonNull(listener, "listener");
        Channel channel = getOrCreateChannel(id);
        if (channel.demandWatchers == null) channel.demandWatchers = new ArrayList<>(1);
        channel.demandWatchers.add(listener);
        if (channel.targets.length > 0) {
            listener.accept(Boolean.TRUE);
        }
        return () -> {
            synchronized (this) {
                if (channel.demandWatchers != null) {
                    channel.demandWatchers.remove(listener);
                }
            }
        };
    }

    private static void applyChannelSubscribers(Channel channel, Subscriber[] targets) {
        boolean wasActive = channel.targets.length > 0;
        boolean nowActive = targets.length > 0;
        channel.allIndexed = computeAllIndexed(targets);
        channel.referencedKeys = mergeReferencedKeys(targets);
        channel.targets = targets;
        if (wasActive != nowActive && channel.demandWatchers != null) {
            for (Consumer<Boolean> watcher : channel.demandWatchers) {
                watcher.accept(nowActive);
            }
        }
    }

    private static boolean computeAllIndexed(Subscriber[] targets) {
        if (targets.length == 0) return false;
        for (Subscriber sub : targets) {
            if (sub.interest == null) return false;
        }
        return true;
    }

    private static @Nullable Set<String> mergeReferencedKeys(Subscriber[] targets) {
        if (targets.length == 0) return Set.of();
        Set<String> union = null;
        for (Subscriber sub : targets) {
            if (sub.referencedKeys == null) return null;
            if (union == null) union = new HashSet<>(sub.referencedKeys);
            else union.addAll(sub.referencedKeys);
        }
        return union == null || union.isEmpty() ? Set.of() : Set.copyOf(union);
    }

    private Subscription scoped(@Nullable Plugin owner, Subscription handle) {
        if (owner == null || hub == null) return handle;
        class ScopedSubscription implements Subscription {
            @Override
            public void close() {
                try {
                    handle.close();
                } finally {
                    hub.forget(owner, this);
                }
            }
        }
        try {
            return hub.track(owner, new ScopedSubscription());
        } catch (RuntimeException error) {
            handle.close();
            throw error;
        }
    }

    private void updateRoute(String id, int slot, Source source, EventOptions options, Subscriber[] subscribers) {
        var key = new EventKey(source.type(), options);
        var targets = Arrays.stream(subscribers).filter(entry -> options.equals(entry.options())).toArray(Subscriber[]::new);
        var binding = targets.length == 0 ? eventBindings.get(key) : eventBindings.computeIfAbsent(key, EventBinding::new);
        if (binding == null) return;
        var routes = new ArrayList<Route>(Arrays.asList(binding.routes));
        int index = 0;
        while (index < routes.size() && !(routes.get(index).id().equals(id) && routes.get(index).source() == source)) {
            index++;
        }
        if (targets.length == 0) {
            if (index < routes.size()) routes.remove(index);
        } else {
            Route route = new Route(id, slot, source, targets, computeAllIndexed(targets), mergeReferencedKeys(targets));
            if (index == routes.size()) routes.add(route);
            else routes.set(index, route);
        }
        binding.routes = routes.isEmpty() ? EMPTY_ROUTES : routes.toArray(Route[]::new);
        if (routes.isEmpty()) {
            eventBindings.remove(key);
            binding.listener.close();
        }
    }

    public int demand(String id) {
        var channel = channels.get(id);
        return channel == null ? 0 : channel.targets.length;
    }

    public int demand(int slot) {
        Channel[] table = channelsBySlot;
        if (slot < 0 || slot >= table.length) return 0;
        Channel channel = table[slot];
        return channel == null ? 0 : channel.targets.length;
    }

    public void publish(String id, @Nullable Player actor, Map<String, String> vars, double amount) {
        var channel = channels.get(id);
        if (channel == null) return;
        var targets = channel.targets;
        if (targets.length == 0) return;
        if (!Double.isFinite(amount) || amount < 0.0) {
            throw new IllegalArgumentException("Signal amount must be nonnegative and finite");
        }
        if (actor != null && !debugger.isActive() && channel.allIndexed && !anyInterested(targets, actor.getUniqueId(), channel.slot)) {
            return;
        }
        dispatchPooled(id, channel, targets, actor, null, amount, null, null, vars);
    }

    public <E> void publish(String id, @Nullable Player actor, @Nullable LivingEntity target, double amount,
                            @Nullable E payload, FactExtractor<? super E> extractor) {
        var channel = channels.get(id);
        if (channel == null) return;
        var targets = channel.targets;
        if (targets.length == 0) return;
        if (!Double.isFinite(amount) || amount < 0.0) {
            throw new IllegalArgumentException("Signal amount must be nonnegative and finite");
        }
        if (actor != null && !debugger.isActive() && channel.allIndexed && !anyInterested(targets, actor.getUniqueId(), channel.slot)) {
            return;
        }
        dispatchPooled(id, channel, targets, actor, target, amount, payload, extractor, null);
    }

    public void publish(TriggerSignal signal) {
        var channel = channels.get(signal.triggerId());
        if (channel == null) return;
        var targets = channel.targets;
        if (targets.length == 0) return;
        dispatchExternal(targets, channel.slot, channel.allIndexed, channel.referencedKeys, signal, null);
    }

    private void dispatchPooled(String id, Channel channel, Subscriber[] targets, @Nullable Player actor,
                                @Nullable LivingEntity target, double amount, @Nullable Object payload,
                                @Nullable FactExtractor<?> extractor, @Nullable Map<String, String> vars) {
        DispatchState state = STATE_LOCAL.get();
        if (state.depth >= MAX_DEPTH) {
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

    private void dispatchExternal(Subscriber[] targets, int slot, boolean allIndexed,
                                  @Nullable Set<String> referencedKeys, TriggerSignal signal,
                                  @Nullable EventMutation mutation) {
        Player actor = signal.actor();
        if (actor != null && !debugger.isActive() && allIndexed && !anyInterested(targets, actor.getUniqueId(), slot)) {
            return;
        }
        DispatchState state = STATE_LOCAL.get();
        int currentDepth = signal instanceof FrozenSignal frozen ? Math.max(state.depth, frozen.depth()) : state.depth;
        if (currentDepth >= MAX_DEPTH) {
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

    private void notifySubscribers(Subscriber[] targets, int slot, TriggerSignal signal, DispatchState state, int depth) {
        if (depth > MAX_DEPTH) {
            warnDepth(signal.triggerId());
            return;
        }
        int previousDepth = state.depth;
        state.depth = Math.max(previousDepth, depth);
        boolean debugging = debugger.isActive();
        UUID actorId = !debugging && signal.actor() != null ? signal.actor().getUniqueId() : null;
        try {
            if (debugging) {
                debugger.observe(signal, "signal");
            }
            for (int i = 0; i < targets.length; i++) {
                Subscriber sub = targets[i];
                if (actorId != null && sub.interest != null && !sub.interest.isInterested(actorId, slot)) {
                    continue;
                }
                try {
                    sub.callback.accept(signal);
                } catch (RuntimeException error) {
                    report(signal.triggerId(), error);
                }
            }
        } finally {
            state.depth = previousDepth;
        }
    }

    private static boolean anyInterested(Subscriber[] targets, UUID actorId, int slot) {
        for (int i = 0; i < targets.length; i++) {
            PlayerInterestIndex interest = targets[i].interest;
            if (interest == null || interest.isInterested(actorId, slot)) {
                return true;
            }
        }
        return false;
    }

    private void warnDepth(String id) {
        if (host != null) {
            host.getSLF4JLogger().warn("Trigger chain exceeded maximum depth at {}", id);
        }
    }

    private void report(String id, RuntimeException error) {
        if (host != null) {
            host.getSLF4JLogger().warn("Trigger {} failed", id, error);
        }
    }

    private void ensureOpen() {
        if (closed) throw new IllegalStateException("Trigger bus is closed");
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        debugger.stop();
        channels.values().forEach(channel -> {
            if (channel.targets.length > 0 && channel.demandWatchers != null) {
                for (Consumer<Boolean> watcher : channel.demandWatchers) {
                    watcher.accept(Boolean.FALSE);
                }
            }
        });
        channels.clear();
        channelsBySlot = new Channel[0];
        eventBindings.values().forEach(binding -> {
            binding.routes = EMPTY_ROUTES;
            binding.listener.close();
        });
        eventBindings.clear();
    }
}
