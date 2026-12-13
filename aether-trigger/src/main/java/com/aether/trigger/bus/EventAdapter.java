package com.aether.trigger.bus;

/**
 * Stateless adapter mapping an incoming Bukkit event onto zero or more signal emissions
 * through a thread-local {@link SignalSink} without intermediate allocations.
 */
@FunctionalInterface
public interface EventAdapter<E> {
    void adapt(E event, SignalSink sink);
}
