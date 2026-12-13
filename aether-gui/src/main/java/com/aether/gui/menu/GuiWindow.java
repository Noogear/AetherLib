package com.aether.gui.menu;

import com.aether.gui.window.SparrowWindows;
import net.momirealms.sparrow.ui.window.Window;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Public handle to an open declarative GUI window, isolating consumers from relocated Sparrow UI types.
 */
public final class GuiWindow {

    private final Window delegate;

    private GuiWindow(Window delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
    }

    static @Nullable GuiWindow wrap(@Nullable Window window) {
        return window != null ? new GuiWindow(window) : null;
    }

    static @Nullable Window unwrap(@Nullable GuiWindow window) {
        return window != null ? window.delegate : null;
    }

    public boolean isOpen() {
        return delegate.isOpen();
    }

    public void open() {
        delegate.open();
    }

    public void close() {
        delegate.close();
    }

    public void backOrClose() {
        delegate.backOrClose();
    }

    public void notifyUpdate(int slot) {
        delegate.notifyUpdate(slot);
    }

    public void playSuccessRipple(int... slots) {
        SparrowWindows.playSuccessRipple(delegate, slots);
    }
}
