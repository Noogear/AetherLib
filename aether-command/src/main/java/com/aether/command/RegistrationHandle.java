package com.aether.command;

import java.util.ArrayList;
import java.util.List;

/**
 * Composable {@link AutoCloseable} teardown handle returned by all registration methods.
 */
@FunctionalInterface
public interface RegistrationHandle extends AutoCloseable {

    RegistrationHandle NOOP = () -> {};

    @Override
    void close();

    default RegistrationHandle and(RegistrationHandle other) {
        if (other == null || other == NOOP) {
            return this;
        }
        return () -> {
            RuntimeException first = null;
            try {
                this.close();
            } catch (RuntimeException ex) {
                first = ex;
            }
            try {
                other.close();
            } catch (RuntimeException ex) {
                if (first == null) first = ex;
                else first.addSuppressed(ex);
            }
            if (first != null) {
                throw first;
            }
        };
    }

    static RegistrationHandle composite(List<? extends AutoCloseable> handles) {
        if (handles == null || handles.isEmpty()) {
            return NOOP;
        }
        List<AutoCloseable> copy = new ArrayList<>(handles);
        return () -> {
            for (int i = copy.size() - 1; i >= 0; i--) {
                try {
                    copy.get(i).close();
                } catch (Throwable ignored) {
                }
            }
        };
    }
}
