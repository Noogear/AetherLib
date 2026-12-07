package com.aether.text.placeholder.registry;

import com.aether.text.placeholder.ExternalPlaceholderBackend;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

public final class AetherPlaceholderHub implements ExternalPlaceholderBackend, AutoCloseable {
    private final AtomicLong generation = new AtomicLong(1);
    private volatile Map<String, Registration> expansions = Map.of();
    private volatile @Nullable ExternalPlaceholderBackend fallback;
    private volatile Runnable listener = () -> {};
    private final java.util.concurrent.ConcurrentHashMap<Object, PlaceholderPolicy> policies = new java.util.concurrent.ConcurrentHashMap<>();
    private final ExternalPlaceholderBackend localOnly = new View();
    private static final ExternalPlaceholderBackend DISABLED = new ExternalPlaceholderBackend() {
        @Override public boolean isAvailable() { return false; }
        @Override public String resolve(@Nullable OfflinePlayer player, String identifier, String params) { return null; }
    };

    public static ExternalPlaceholderBackend disabledView() {
        return DISABLED;
    }

    public static AetherPlaceholderHub createLocal() {
        return new AetherPlaceholderHub();
    }

    public CompiledExpansion register(Object owner, String identifier, String author, String version, boolean exportToPapi) {
        var expansion = new CompiledExpansion(identifier, author, version, exportToPapi, this::changed);
        synchronized (this) {
            Map<String, Registration> next = new HashMap<>(expansions);
            if (next.putIfAbsent(expansion.identifier(), new Registration(owner, expansion)) != null) {
                throw new IllegalArgumentException("Duplicate placeholder expansion: " + identifier);
            }
            expansions = Map.copyOf(next);
        }
        changed();
        return expansion;
    }

    public void unregisterOwner(Object owner) {
        policies.remove(owner);
        synchronized (this) {
            Map<String, Registration> next = new HashMap<>(expansions);
            if (!next.values().removeIf(registration -> {
                if (!registration.owner().equals(owner)) return false;
                registration.expansion().retire();
                return true;
            })) {
                return;
            }
            expansions = Map.copyOf(next);
        }
        changed();
    }

    public Collection<CompiledExpansion> expansions() {
        return expansions.values().stream().map(Registration::expansion).toList();
    }

    public void invalidatePlayer(java.util.UUID playerId) {
        for (Registration entry : expansions.values()) {
            entry.expansion().invalidatePlayer(playerId, null);
        }
    }

    public void clearCaches() {
        for (Registration entry : expansions.values()) {
            entry.expansion().clearCache();
        }
    }

    public synchronized void setFallback(@Nullable ExternalPlaceholderBackend backend) {
        var previous = fallback;
        if (previous == backend) return;
        fallback = backend;
        generation.addAndGet(1 + (previous == null ? 0 : previous.generation()));
    }

    public void onChange(Runnable listener) {
        this.listener = listener;
    }

    private void changed() {
        generation.incrementAndGet();
        listener.run();
    }

    public void setPolicy(Object owner, PlaceholderPolicy policy) {
        if (policy == PlaceholderPolicy.ALL) {
            policies.remove(owner);
        } else {
            policies.put(owner, policy);
        }
    }

    public ExternalPlaceholderBackend viewFor(@Nullable Object owner) {
        return view(owner == null ? PlaceholderPolicy.ALL : policies.getOrDefault(owner, PlaceholderPolicy.ALL));
    }

    public ExternalPlaceholderBackend view(PlaceholderPolicy policy) {
        return switch (policy) {
            case ALL -> this;
            case LOCAL_ONLY -> localOnly;
            case DISABLED -> DISABLED;
        };
    }

    @Override
    public long generation() {
        var backend = fallback;
        return generation.get() + (backend == null ? 0 : backend.generation());
    }

    private @Nullable CompiledExpansion expansion(String identifier) {
        Registration registration = expansions.get(identifier);
        return registration == null ? null : registration.expansion();
    }

    @Override
    public @Nullable Object lookupEntryHandle(String identifier, @Nullable String staticParams) {
        return lookupEntryHandle(identifier, staticParams, false);
    }

    @Override
    public @Nullable Object lookupEntryHandle(String identifier, @Nullable String staticParams, boolean relational) {
        var expansion = expansion(identifier);
        if (expansion != null) {
            if (staticParams == null) return new DynamicHandle(expansion);
            var route = expansion.lookup(staticParams, relational);
            if (route != null) return route;
        }
        var backend = fallback;
        if (backend != null) {
            if (backend.generation() <= 0) {
                return new FallbackHandle(backend, null, identifier);
            }
            Object handle = backend.lookupEntryHandle(identifier, staticParams, relational);
            return handle == null ? null : new FallbackHandle(backend, handle, identifier);
        }
        return null;
    }

    private static @Nullable Object localHandle(CompiledExpansion expansion, @Nullable String params, boolean relational) {
        return params == null ? expansion : expansion.lookup(params, relational);
    }

    @Override
    public @Nullable String resolve(@Nullable OfflinePlayer target, String identifier, String params) {
        return resolveStandard(expansion(identifier), target, identifier, params);
    }

    @Override
    public @Nullable String resolveRelational(@Nullable Player viewer, @Nullable Player target, String identifier, String params) {
        return resolveRelational(expansion(identifier), viewer, target, identifier, params);
    }

    private @Nullable String resolveStandard(@Nullable CompiledExpansion expansion, @Nullable OfflinePlayer target,
                                             String identifier, String params) {
        var route = expansion == null ? null : expansion.lookup(params, false);
        if (route != null) return route.resolve(target, null);
        var backend = fallback;
        return backend == null ? null : backend.resolve(target, identifier, params);
    }

    private @Nullable String resolveRelational(@Nullable CompiledExpansion expansion, @Nullable Player viewer,
                                               @Nullable Player target, String identifier, String params) {
        if (viewer == null || target == null) return null;
        var route = expansion == null ? null : expansion.lookup(params, true);
        if (route != null) return route.resolve(target, viewer);
        var backend = fallback;
        return backend == null ? null : backend.resolveRelational(viewer, target, identifier, params);
    }

    @Override
    public @Nullable String resolveWithHandle(Object handle, @Nullable OfflinePlayer target, String params) {
        return switch (handle) {
            case CompiledExpansion.Route slot -> slot.resolve(target, null);
            case CompiledExpansion expansion -> expansion.resolve(target, params);
            case DynamicHandle dynamic -> resolveStandard(dynamic.expansion(), target, dynamic.expansion().identifier(), params);
            case FallbackHandle external -> external.handle() == null
                    ? external.backend().resolve(target, external.identifier(), params)
                    : external.backend().resolveWithHandle(external.handle(), target, params);
            default -> null;
        };
    }

    @Override
    public @Nullable String resolveRelationalWithHandle(Object handle, @Nullable Player viewer, @Nullable Player target, String params) {
        if (viewer == null || target == null) {
            return null;
        }
        return switch (handle) {
            case CompiledExpansion.Route slot -> slot.resolve(target, viewer);
            case CompiledExpansion expansion -> expansion.resolveRelational(viewer, target, params);
            case DynamicHandle dynamic -> resolveRelational(dynamic.expansion(), viewer, target, dynamic.expansion().identifier(), params);
            case FallbackHandle external -> external.handle() == null
                    ? external.backend().resolveRelational(viewer, target, external.identifier(), params)
                    : external.backend().resolveRelationalWithHandle(external.handle(), viewer, target, params);
            default -> null;
        };
    }

    @Override
    public void close() {
        synchronized (this) {
            expansions.values().forEach(entry -> entry.expansion().retire());
            expansions = Map.of();
        }
        policies.clear();
        changed();
        setFallback(null);
    }

    private final class View implements ExternalPlaceholderBackend {
        @Override public long generation() { return generation.get(); }

        @Override
        public @Nullable Object lookupEntryHandle(String identifier, @Nullable String staticParams) {
            return lookupEntryHandle(identifier, staticParams, false);
        }

        @Override
        public @Nullable Object lookupEntryHandle(String identifier, @Nullable String staticParams, boolean relational) {
            var expansion = expansion(identifier);
            return expansion == null ? null : localHandle(expansion, staticParams, relational);
        }

        @Override
        public @Nullable String resolve(@Nullable OfflinePlayer target, String identifier, String params) {
            var expansion = expansion(identifier);
            return expansion == null ? null : expansion.resolve(target, params);
        }

        @Override
        public @Nullable String resolveRelational(@Nullable Player viewer, @Nullable Player target, String identifier, String params) {
            var expansion = expansion(identifier);
            return expansion == null ? null : expansion.resolveRelational(viewer, target, params);
        }

        @Override
        public @Nullable String resolveWithHandle(Object handle, @Nullable OfflinePlayer target, String params) {
            return AetherPlaceholderHub.this.resolveWithHandle(handle, target, params);
        }

        @Override
        public @Nullable String resolveRelationalWithHandle(Object handle, @Nullable Player viewer, @Nullable Player target, String params) {
            return AetherPlaceholderHub.this.resolveRelationalWithHandle(handle, viewer, target, params);
        }
    }

    private record Registration(Object owner, CompiledExpansion expansion) { }
    private record DynamicHandle(CompiledExpansion expansion) { }
    private record FallbackHandle(ExternalPlaceholderBackend backend, @Nullable Object handle, String identifier) { }
}
