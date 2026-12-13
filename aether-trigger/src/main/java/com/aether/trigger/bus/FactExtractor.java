package com.aether.trigger.bus;

import com.aether.item.RegistryKeys;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Set;

/**
 * Stateless per-channel lazy fact extractor for zero-allocation synchronous signal dispatch.
 * Methods are only invoked when a filter, condition, template, or cross-region snapshot requests a key.
 */
public interface FactExtractor<E> {
    FactExtractor<Object> EMPTY = new FactExtractor<>() {
        @Override
        public @Nullable Object raw(Object event, MutableSignal signal, String key) {
            return null;
        }

        @Override
        public Set<String> keys() {
            return Set.of();
        }
    };

    @SuppressWarnings("unchecked")
    static <E> FactExtractor<E> empty() {
        return (FactExtractor<E>) EMPTY;
    }

    @Nullable Object raw(E event, MutableSignal signal, String key);

    default double numeric(E event, MutableSignal signal, String key) {
        return Double.NaN;
    }

    default @Nullable Boolean bool(E event, MutableSignal signal, String key) {
        return null;
    }

    default @Nullable String string(E event, MutableSignal signal, String key) {
        return RegistryKeys.format(raw(event, signal, key));
    }

    /** Optional lazy attachment extractor for {@link TriggerSignal#ITEM}. */
    default @Nullable ItemStack item(E event, MutableSignal signal) {
        return null;
    }

    /** Full set of fact keys exposed by this channel when performing an unfiltered snapshot. */
    Set<String> keys();
}
