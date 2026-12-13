package com.aether.advancement.scope;

import com.aether.runtime.hub.AetherServiceHub;
import com.aether.trigger.scope.ScopeType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public final class TeamPolicyRegistry {
    private final ConcurrentHashMap<ScopeType, TeamAdvancementPolicy> providers = new ConcurrentHashMap<>();

    public AutoCloseable register(@Nullable Plugin owner, TeamAdvancementPolicy policy) {
        Objects.requireNonNull(policy, "policy");
        var type = policy.scopeType();
        if (type != ScopeType.ISLAND && type != ScopeType.TEAM) {
            throw new IllegalArgumentException("Invalid team scope: " + type);
        }
        if (providers.putIfAbsent(type, policy) != null) {
            throw new IllegalStateException("Team reward policy already registered for " + type);
        }
        if (owner == null) {
            return () -> providers.remove(type, policy);
        }
        var hub = AetherServiceHub.forPlugin(owner);
        class Registration implements AutoCloseable {
            @Override
            public void close() {
                providers.remove(type, policy);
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

    public Optional<TeamAdvancementPolicy> find(@Nullable ScopeType scopeType) {
        return scopeType == null ? Optional.empty() : Optional.ofNullable(providers.get(scopeType));
    }
}
