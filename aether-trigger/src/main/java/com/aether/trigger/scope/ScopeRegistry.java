package com.aether.trigger.scope;

import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

public final class ScopeRegistry {
    public static final String SERVER_SCOPE_KEY = "global";

    public enum Change { JOINED, LEFT, RESET, DELETED }

    public record ScopeEvent(Change change, ScopeType scope, Object scopeKey, @Nullable UUID playerId) {
        public ScopeEvent {
            Objects.requireNonNull(change, "change");
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(scopeKey, "scopeKey");
        }
    }

    private record Observer(@Nullable Plugin owner, Consumer<ScopeEvent> callback) {}

    private final CopyOnWriteArrayList<Observer> observers = new CopyOnWriteArrayList<>();
    private final ConcurrentHashMap<ScopeType, ScopeProvider> providers = new ConcurrentHashMap<>();

    public AutoCloseable listen(@Nullable Plugin owner, Consumer<ScopeEvent> callback) {
        var observer = new Observer(owner, Objects.requireNonNull(callback, "callback"));
        observers.add(observer);
        if (owner == null) {
            return () -> observers.remove(observer);
        }
        var hub = AetherServiceHub.forPlugin(owner);
        AutoCloseable handle = new AutoCloseable() {
            @Override
            public void close() {
                observers.remove(observer);
                hub.forget(owner, this);
            }
        };
        try {
            return hub.track(owner, handle);
        } catch (RuntimeException error) {
            observers.remove(observer);
            throw error;
        }
    }

    public @Nullable Object resolveScopeKey(ScopeType scope, @Nullable UUID playerId) {
        Objects.requireNonNull(scope, "scope");
        return switch (scope) {
            case SERVER -> SERVER_SCOPE_KEY;
            case PLAYER -> playerId;
            case ISLAND, TEAM -> {
                if (playerId == null) yield null;
                ScopeProvider provider = providers.get(scope);
                yield provider == null ? null : provider.resolveScopeKey(playerId);
            }
        };
    }

    public Collection<UUID> onlineMembers(ScopeType scope, Object scopeKey) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(scopeKey, "scopeKey");
        return switch (scope) {
            case PLAYER -> scopeKey instanceof UUID id ? List.of(id) : List.of();
            case SERVER -> {
                if (Bukkit.getServer() == null) yield List.of();
                var online = Bukkit.getOnlinePlayers();
                List<UUID> ids = new ArrayList<>(online.size());
                for (Player player : online) {
                    ids.add(player.getUniqueId());
                }
                yield ids;
            }
            case ISLAND, TEAM -> {
                ScopeProvider provider = providers.get(scope);
                if (provider == null) yield List.of();
                Collection<UUID> members = provider.onlineMembers(scopeKey);
                yield members == null ? List.of() : members;
            }
        };
    }

    public String displayName(ScopeType scope, Object scopeKey) {
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(scopeKey, "scopeKey");
        if (scope == ScopeType.ISLAND || scope == ScopeType.TEAM) {
            ScopeProvider provider = providers.get(scope);
            if (provider != null) {
                return provider.displayName(scopeKey);
            }
        }
        return scopeKey.toString();
    }

    public void notifyMemberJoined(ScopeType scope, Object scopeKey, UUID playerId) {
        fire(new ScopeEvent(Change.JOINED, scope, scopeKey, Objects.requireNonNull(playerId, "playerId")));
    }

    public void notifyMemberLeft(ScopeType scope, Object scopeKey, UUID playerId) {
        fire(new ScopeEvent(Change.LEFT, scope, scopeKey, Objects.requireNonNull(playerId, "playerId")));
    }

    public void notifyScopeReset(ScopeType scope, Object scopeKey) {
        fire(new ScopeEvent(Change.RESET, scope, scopeKey, null));
    }

    public void notifyScopeDeleted(ScopeType scope, Object scopeKey) {
        fire(new ScopeEvent(Change.DELETED, scope, scopeKey, null));
    }

    private void fire(ScopeEvent event) {
        for (Observer observer : observers) {
            try {
                observer.callback.accept(event);
            } catch (RuntimeException error) {
                if (observer.owner != null) {
                    observer.owner.getSLF4JLogger().warn("Scope event failed: {}", event, error);
                }
            }
        }
    }

    public AutoCloseable register(@Nullable Plugin owner, ScopeProvider provider) {
        Objects.requireNonNull(provider, "provider");
        var type = provider.scopeType();
        if (type != ScopeType.ISLAND && type != ScopeType.TEAM) {
            throw new IllegalArgumentException("Invalid team scope: " + type);
        }
        if (providers.putIfAbsent(type, provider) != null) {
            throw new IllegalStateException("Team provider already registered for " + type);
        }
        if (owner == null) {
            return () -> providers.remove(type, provider);
        }
        var hub = AetherServiceHub.forPlugin(owner);
        class Registration implements AutoCloseable {
            @Override
            public void close() {
                providers.remove(type, provider);
                hub.forget(owner, this);
            }
        }
        var registration = new Registration();
        try {
            return hub.track(owner, registration);
        } catch (RuntimeException error) {
            registration.close();
            throw error;
        }
    }

    public @Nullable ScopeProvider provider(ScopeType type) {
        return providers.get(type);
    }
}
