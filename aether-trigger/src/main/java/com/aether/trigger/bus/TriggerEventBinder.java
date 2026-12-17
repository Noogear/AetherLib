package com.aether.trigger.bus;

import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static com.aether.trigger.bus.TriggerChannelRegistry.EMPTY_ROUTES;
import static com.aether.trigger.bus.TriggerChannelRegistry.Route;
import static com.aether.trigger.bus.TriggerChannelRegistry.Source;
import static com.aether.trigger.bus.TriggerChannelRegistry.Subscriber;
import static com.aether.trigger.bus.TriggerChannelRegistry.computeAllIndexed;
import static com.aether.trigger.bus.TriggerChannelRegistry.mergeReferencedKeys;

/**
 * Lazy demand-driven Bukkit event listener binder extracted from {@link TriggerBus}.
 */
final class TriggerEventBinder {

    private final TriggerBus.EventBinder binder;
    private final TriggerSignalDispatcher dispatcher;
    private final Map<TriggerBus.EventKey, EventBinding> bindings = new HashMap<>();

    TriggerEventBinder(TriggerBus.EventBinder binder, TriggerSignalDispatcher dispatcher) {
        this.binder = binder;
        this.dispatcher = dispatcher;
    }

    void updateRoute(String id, int slot, Source source, TriggerBus.EventOptions options, Subscriber[] subscribers) {
        var key = new TriggerBus.EventKey(source.type(), options);
        var targets = Arrays.stream(subscribers).filter(e -> options.equals(e.options())).toArray(Subscriber[]::new);
        var binding = targets.length == 0 ? bindings.get(key) : bindings.computeIfAbsent(key, EventBinding::new);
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
            bindings.remove(key);
            binding.listener.close();
        }
    }

    void closeAll() {
        bindings.values().forEach(binding -> {
            binding.routes = EMPTY_ROUTES;
            binding.listener.close();
        });
        bindings.clear();
    }

    private final class EventBinding {
        private volatile Route[] routes = EMPTY_ROUTES;
        private final TriggerBus.Subscription listener;

        private EventBinding(TriggerBus.EventKey key) {
            boolean allowMutation = key.options().priority() != EventPriority.MONITOR;
            boolean ignoreCancelled = key.options().ignoreCancelled();
            Class<? extends Event> eventType = key.type();
            listener = binder.bind(key, event -> {
                if (!eventType.isInstance(event)) return;
                Cancellable cancellable = event instanceof Cancellable c ? c : null;
                if (ignoreCancelled && cancellable != null && cancellable.isCancelled()) return;
                Cancellable mutable = allowMutation && cancellable != null && !event.isAsynchronous() ? cancellable : null;
                Route[] current = routes;
                var state = TriggerSignalDispatcher.STATE_LOCAL.get();
                for (Route route : current) {
                    Source source = route.source();
                    if (source.adapter() != null) {
                        var prevDisp = state.activeDispatcher;
                        var prevRoute = state.activeRoute;
                        var prevEvent = state.activeEvent;
                        var prevCancel = state.activeCancellable;
                        state.activeDispatcher = dispatcher;
                        state.activeRoute = route;
                        state.activeEvent = event;
                        state.activeCancellable = mutable;
                        try {
                            source.adapter().adapt(event, state);
                        } catch (RuntimeException error) {
                            dispatcher.report(route.id(), error);
                        } finally {
                            state.activeDispatcher = prevDisp;
                            state.activeRoute = prevRoute;
                            state.activeEvent = prevEvent;
                            state.activeCancellable = prevCancel;
                        }
                    } else if (source.legacyCapture() != null) {
                        EventMutation mutation = null;
                        try {
                            TriggerSignal signal = source.legacyCapture().apply(event);
                            if (signal == null) continue;
                            if (mutable != null) mutation = new EventMutation(mutable);
                            dispatcher.dispatchExternal(route.targets(), route.slot(), route.allIndexed(),
                                    route.referencedKeys(), signal, mutation);
                        } catch (RuntimeException error) {
                            dispatcher.report(route.id(), error);
                        } finally {
                            if (mutation != null) mutation.expire();
                        }
                    }
                }
            });
        }
    }
}
