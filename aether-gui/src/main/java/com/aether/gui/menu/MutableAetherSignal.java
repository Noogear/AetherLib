package com.aether.gui.menu;

import net.momirealms.sparrow.ui.state.MutableSignal;

import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * Mutable reactive signal backed by Sparrow UI's relocated {@code MutableSignal}.
 */
public final class MutableAetherSignal<T> extends AetherSignal<T> {

    private final MutableSignal<T> mutableDelegate;

    MutableAetherSignal(MutableSignal<T> delegate) {
        super(delegate);
        this.mutableDelegate = delegate;
    }

    public void set(T value) {
        mutableDelegate.set(value);
    }

    public void update(UnaryOperator<T> updater) {
        Objects.requireNonNull(updater, "updater");
        mutableDelegate.set(updater.apply(mutableDelegate.get()));
    }
}
