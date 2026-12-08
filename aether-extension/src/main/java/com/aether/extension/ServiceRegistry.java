package com.aether.extension;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe generic priority service registry with lock-free reads and pre-built immutable snapshots.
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
        return new Impl();
    }

    default <T> Registration<T> register(Class<T> serviceType, T implementation, String ownerId) {
        return register(serviceType, implementation, ownerId, ServicePriority.NORMAL);
    }

    <T> Registration<T> register(Class<T> serviceType, T implementation, String ownerId, ServicePriority priority);
    <T> boolean unregister(Registration<T> registration);
    int unregisterAll(String ownerId);
    <T> Optional<T> find(Class<T> serviceType);
    <T> List<T> findAll(Class<T> serviceType);
    default <T> T getOrDefault(Class<T> serviceType, T fallback) { return find(serviceType).orElse(fallback); }
    List<Registration<?>> snapshotAll();
    void clear();

    final class Impl implements ServiceRegistry {
        private static final Comparator<Registration<?>> ORDER = Comparator
                .<Registration<?>>comparingInt(r -> r.priority().ordinal())
                .reversed()
                .thenComparing(Comparator.comparingLong((Registration<?> r) -> r.sequence()).reversed());

        private record Bucket(List<Registration<?>> regs, List<Object> instances) {
            static Bucket of(List<Registration<?>> sorted) {
                List<Object> inst = new ArrayList<>(sorted.size());
                for (Registration<?> r : sorted) inst.add(r.instance());
                return new Bucket(List.copyOf(sorted), List.copyOf(inst));
            }
        }

        private final ConcurrentHashMap<Class<?>, Bucket> byType = new ConcurrentHashMap<>();
        private final AtomicLong seq = new AtomicLong();

        @Override
        public <T> Registration<T> register(Class<T> serviceType, T implementation, String ownerId, ServicePriority priority) {
            Objects.requireNonNull(serviceType, "serviceType");
            Objects.requireNonNull(implementation, "implementation");
            Objects.requireNonNull(ownerId, "ownerId");
            Objects.requireNonNull(priority, "priority");
            if (!serviceType.isInstance(implementation)) {
                throw new IllegalArgumentException(implementation.getClass().getName() + " does not implement " + serviceType.getName());
            }
            Registration<T> reg = new Registration<>(serviceType, implementation, ownerId, priority, seq.incrementAndGet());
            byType.compute(serviceType, (_, existing) -> {
                List<Registration<?>> next = existing != null ? new ArrayList<>(existing.regs) : new ArrayList<>(2);
                next.add(reg);
                next.sort(ORDER);
                return Bucket.of(next);
            });
            return reg;
        }

        @Override
        public <T> boolean unregister(Registration<T> registration) {
            if (registration == null) return false;
            boolean[] removed = {false};
            byType.computeIfPresent(registration.type(), (_, existing) -> {
                List<Registration<?>> next = new ArrayList<>(existing.regs.size());
                for (Registration<?> r : existing.regs) {
                    if (r.sequence() == registration.sequence() && r.instance() == registration.instance()) removed[0] = true;
                    else next.add(r);
                }
                return next.isEmpty() ? null : Bucket.of(next);
            });
            return removed[0];
        }

        @Override
        public int unregisterAll(String ownerId) {
            if (ownerId == null || ownerId.isBlank()) return 0;
            int total = 0;
            for (Class<?> type : List.copyOf(byType.keySet())) {
                int[] count = {0};
                byType.computeIfPresent(type, (_, existing) -> {
                    List<Registration<?>> next = new ArrayList<>(existing.regs.size());
                    for (Registration<?> r : existing.regs) {
                        if (ownerId.equals(r.ownerId())) count[0]++;
                        else next.add(r);
                    }
                    return next.isEmpty() ? null : Bucket.of(next);
                });
                total += count[0];
            }
            return total;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> Optional<T> find(Class<T> serviceType) {
            Objects.requireNonNull(serviceType, "serviceType");
            Bucket b = byType.get(serviceType);
            return b == null || b.instances.isEmpty() ? Optional.empty() : Optional.of((T) b.instances.getFirst());
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> List<T> findAll(Class<T> serviceType) {
            Objects.requireNonNull(serviceType, "serviceType");
            Bucket b = byType.get(serviceType);
            return b == null ? List.of() : (List<T>) b.instances;
        }

        @Override
        public List<Registration<?>> snapshotAll() {
            List<Registration<?>> out = new ArrayList<>();
            for (Bucket b : byType.values()) out.addAll(b.regs);
            out.sort(Comparator.comparing((Registration<?> r) -> r.type().getName()).thenComparing(ORDER));
            return List.copyOf(out);
        }

        @Override
        public void clear() { byType.clear(); }
    }
}
