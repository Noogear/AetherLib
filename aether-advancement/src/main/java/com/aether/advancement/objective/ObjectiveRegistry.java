package com.aether.advancement.objective;

import com.aether.runtime.hub.AetherServiceHub;
import com.aether.trigger.bus.TriggerBus;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

public final class ObjectiveRegistry {
    private final @Nullable AetherServiceHub hub;
    private final ConcurrentHashMap<String, StatefulSampler> samplers = new ConcurrentHashMap<>();
    private volatile @Nullable NearbyScanHook nearbyScanHook;

    public ObjectiveRegistry(@Nullable AetherServiceHub hub) {
        this.hub = hub;
    }

    public AutoCloseable registerStateful(@Nullable Plugin owner, String triggerId, StatefulSampler sampler) {
        TriggerBus.validateId(triggerId);
        Objects.requireNonNull(sampler, "sampler");
        if (samplers.putIfAbsent(triggerId, sampler) != null) {
            throw new IllegalArgumentException("Stateful objective already registered: " + triggerId);
        }
        if (owner == null || hub == null) {
            return () -> samplers.remove(triggerId, sampler);
        }
        var handle = new AutoCloseable() {
            @Override
            public void close() {
                samplers.remove(triggerId, sampler);
                hub.forget(owner, this);
            }
        };
        try {
            return hub.track(owner, handle);
        } catch (RuntimeException error) {
            samplers.remove(triggerId, sampler);
            throw error;
        }
    }

    public Optional<StatefulSampler> findStateful(String triggerId) {
        return Optional.ofNullable(samplers.get(triggerId));
    }

    public void setNearbyScanHook(@Nullable NearbyScanHook hook) {
        this.nearbyScanHook = hook;
    }

    public @Nullable NearbyScanHook nearbyScanHook() {
        return nearbyScanHook;
    }
}
