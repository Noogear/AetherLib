package com.aether.gui.menu;

import net.momirealms.sparrow.ui.state.KeyedSignal;

import java.util.Objects;

/**
 * Public keyed reactive signal shielding business plugins from the relocated Sparrow UI backend.
 */
public final class KeyedAetherSignal<K, V> {

    private final KeyedSignal<K, V> delegate;

    KeyedAetherSignal(KeyedSignal<K, V> delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    public V get(K key) {
        return delegate.get(key);
    }

    KeyedSignal<K, V> unwrap() {
        return delegate;
    }
}
