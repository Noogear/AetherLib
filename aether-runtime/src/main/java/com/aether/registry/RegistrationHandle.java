package com.aether.registry;

/**
 * Deterministic, exception-free registration handle that unregisters a single entry when closed.
 * Can be tracked directly by {@link com.aether.runtime.ResourceScope} or {@code ComponentContainer}.
 */
@FunctionalInterface
public interface RegistrationHandle extends AutoCloseable {

    RegistrationHandle NOOP = () -> {};

    @Override
    void close();

    /** Combines multiple handles into a single LIFO handle. */
    static RegistrationHandle composite(RegistrationHandle... handles) {
        if (handles == null || handles.length == 0) {
            return NOOP;
        }
        RegistrationHandle[] copy = handles.clone();
        return () -> {
            for (int i = copy.length - 1; i >= 0; i--) {
                if (copy[i] != null) {
                    copy[i].close();
                }
            }
        };
    }
}
