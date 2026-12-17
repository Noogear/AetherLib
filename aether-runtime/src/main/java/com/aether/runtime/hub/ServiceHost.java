package com.aether.runtime.hub;

import com.aether.registry.RegistrationHandle;
import com.aether.runtime.ResourceScope;
import org.bukkit.plugin.ServicePriority;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Low-level service container SPI implemented by {@code ComponentContainer} in {@code aether-kernel},
 * allowing {@link AetherServiceHub} in {@code aether-runtime} to delegate directly to the root
 * component container without a circular module dependency.
 */
public interface ServiceHost extends AutoCloseable {

    <T> Optional<T> find(Class<T> type);

    <T> List<T> findAll(Class<T> type);

    <T> T getOrCreate(Class<T> type, Supplier<T> factory);

    <T> RegistrationHandle register(Class<T> type, T implementation, ServicePriority priority);

    ResourceScope scopeFor(String ownerKey);

    void closeOwner(String ownerKey);

    List<String> activeOwners();

    List<String> registeredTypes();

    boolean isClosed();

    @Override
    void close();
}
