package com.aether.gui.menu;

import net.momirealms.sparrow.ui.state.Signal;

import java.util.Objects;
import java.util.function.BiPredicate;
import java.util.function.Function;

/**
 * Public reactive signal abstraction shielding business plugins from the relocated
 * Sparrow UI backend.
 */
public class AetherSignal<T> {

    private final Signal<T> delegate;

    AetherSignal(Signal<T> delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    public static <T> MutableAetherSignal<T> of(T initial) {
        return new MutableAetherSignal<>(Signal.of(initial));
    }

    public static <T> MutableAetherSignal<T> of(T initial, BiPredicate<T, T> equality) {
        Objects.requireNonNull(equality, "equality");
        return new MutableAetherSignal<>(Signal.of(initial, equality));
    }

    public T get() {
        return delegate.get();
    }

    public <R> AetherSignal<R> map(Function<? super T, ? extends R> mapper) {
        Objects.requireNonNull(mapper, "mapper");
        return new AetherSignal<>(delegate.map(mapper::apply));
    }

    Signal<T> unwrap() {
        return delegate;
    }
}
