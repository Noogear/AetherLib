package com.aether.extension;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Thread-safe generic priority service registry supporting multi-provider registration,
 * owner-scoped bulk unregistration, automatic fallback to lower-priority providers, and
 * diagnostic snapshots.
 */
public interface ServiceRegistry {

    record Registration<T>(
            Class<T> type,
            T instance,
            String ownerId,
            ServicePriority priority,
            long sequence
    ) {
        public Registration {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(instance, "instance");
            Objects.requireNonNull(ownerId, "ownerId");
            Objects.requireNonNull(priority, "priority");
        }
    }

    static ServiceRegistry create() {
        return new DefaultServiceRegistry();
    }

    default <T> Registration<T> register(Class<T> serviceType, T implementation, String ownerId) {
        return register(serviceType, implementation, ownerId, ServicePriority.NORMAL);
    }

    <T> Registration<T> register(
            Class<T> serviceType,
            T implementation,
            String ownerId,
            ServicePriority priority
    );

    <T> boolean unregister(Registration<T> registration);

    int unregisterAll(String ownerId);

    /**
     * Returns the currently active highest-priority implementation (breaking ties by most recent registration).
     */
    <T> Optional<T> find(Class<T> serviceType);

    /**
     * Returns all registered implementations ordered from highest to lowest priority.
     */
    <T> List<T> findAll(Class<T> serviceType);

    default <T> T getOrDefault(Class<T> serviceType, T fallback) {
        return find(serviceType).orElse(fallback);
    }

    /**
     * Returns an immutable snapshot of all active registrations across all service types
     * (useful for diagnostic commands such as {@code /asky doctor}).
     */
    List<Registration<?>> snapshotAll();

    void clear();
}
