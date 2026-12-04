package com.aether.extension;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Default lock-free-read {@link ServiceRegistry} implementation backed by copy-on-write sorted snapshots.
 */
public final class DefaultServiceRegistry implements ServiceRegistry {

    private static final Comparator<Registration<?>> ORDER = Comparator
            .<Registration<?>>comparingInt(r -> r.priority().ordinal())
            .reversed()
            .thenComparing(Comparator.comparingLong((Registration<?> r) -> r.sequence()).reversed());

    private final ConcurrentHashMap<Class<?>, List<Registration<?>>> byType = new ConcurrentHashMap<>();
    private final AtomicLong seq = new AtomicLong();

    @Override
    public <T> Registration<T> register(
            Class<T> serviceType,
            T implementation,
            String ownerId,
            ServicePriority priority
    ) {
        Objects.requireNonNull(serviceType, "serviceType");
        Objects.requireNonNull(implementation, "implementation");
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(priority, "priority");
        if (!serviceType.isInstance(implementation)) {
            throw new IllegalArgumentException(
                    implementation.getClass().getName() + " does not implement " + serviceType.getName()
            );
        }
        Registration<T> reg = new Registration<>(serviceType, implementation, ownerId, priority, seq.incrementAndGet());
        byType.compute(serviceType, (k, existing) -> {
            List<Registration<?>> next = existing != null ? new ArrayList<>(existing) : new ArrayList<>(2);
            next.add(reg);
            next.sort(ORDER);
            return List.copyOf(next);
        });
        return reg;
    }

    @Override
    public <T> boolean unregister(Registration<T> registration) {
        if (registration == null) {
            return false;
        }
        boolean[] removed = {false};
        byType.computeIfPresent(registration.type(), (k, existing) -> {
            List<Registration<?>> next = new ArrayList<>(existing.size());
            for (Registration<?> r : existing) {
                if (r.sequence() == registration.sequence() && r.instance() == registration.instance()) {
                    removed[0] = true;
                } else {
                    next.add(r);
                }
            }
            return next.isEmpty() ? null : List.copyOf(next);
        });
        return removed[0];
    }

    @Override
    public int unregisterAll(String ownerId) {
        if (ownerId == null || ownerId.isBlank()) {
            return 0;
        }
        int totalRemoved = 0;
        for (Class<?> type : List.copyOf(byType.keySet())) {
            int[] removedForType = {0};
            byType.computeIfPresent(type, (k, existing) -> {
                List<Registration<?>> next = new ArrayList<>(existing.size());
                for (Registration<?> r : existing) {
                    if (ownerId.equals(r.ownerId())) {
                        removedForType[0]++;
                    } else {
                        next.add(r);
                    }
                }
                return next.isEmpty() ? null : List.copyOf(next);
            });
            totalRemoved += removedForType[0];
        }
        return totalRemoved;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> Optional<T> find(Class<T> serviceType) {
        Objects.requireNonNull(serviceType, "serviceType");
        List<Registration<?>> list = byType.get(serviceType);
        if (list == null || list.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of((T) list.getFirst().instance());
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> List<T> findAll(Class<T> serviceType) {
        Objects.requireNonNull(serviceType, "serviceType");
        List<Registration<?>> list = byType.get(serviceType);
        if (list == null || list.isEmpty()) {
            return List.of();
        }
        List<T> result = new ArrayList<>(list.size());
        for (Registration<?> reg : list) {
            result.add((T) reg.instance());
        }
        return List.copyOf(result);
    }

    @Override
    public List<Registration<?>> snapshotAll() {
        List<Registration<?>> out = new ArrayList<>();
        for (List<Registration<?>> list : byType.values()) {
            out.addAll(list);
        }
        out.sort(Comparator.comparing((Registration<?> r) -> r.type().getName()).thenComparing(ORDER));
        return List.copyOf(out);
    }

    @Override
    public void clear() {
        byType.clear();
    }
}
