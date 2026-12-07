package com.aether.gui.menu;

import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.function.IntConsumer;
import java.util.function.IntPredicate;
import java.util.function.LongSupplier;

final class SlotStateController {
    @FunctionalInterface
    interface Scheduler {
        @Nullable Runnable schedule(int seconds, Runnable expire);
    }

    record State(int slot, String name, int seconds, long generation, long expiresAt, @Nullable Object entry) {}

    private final IntPredicate frozen;
    private final IntConsumer refresh;
    private final Scheduler scheduler;
    private final LongSupplier clock;
    private volatile @Nullable State active;
    private @Nullable Runnable cancelTimer;
    private long generation;

    SlotStateController(Window window, @Nullable Plugin plugin) {
        this(window::frozenAt, window::notifyUpdate, (seconds, expire) -> {
            if (plugin == null || !plugin.isEnabled()) return null;
            var task = window.viewer().getScheduler().runDelayed(plugin, ignored -> {
                if (window.isOpen()) expire.run();
            }, null, seconds * 20L);
            return task != null ? task::cancel : null;
        }, System::nanoTime);
    }

    SlotStateController(IntPredicate frozen, IntConsumer refresh, Scheduler scheduler, LongSupplier clock) {
        this.frozen = frozen;
        this.refresh = refresh;
        this.scheduler = scheduler;
        this.clock = clock;
    }

    static @Nullable SlotStateController from(@Nullable ItemClick click) {
        return click == null ? null : fromWindow(click.window());
    }

    static @Nullable SlotStateController fromWindow(@Nullable Window window) {
        MenuSession session = window != null ? window.data(MenuSession.class) : null;
        return session != null ? session.slotState() : null;
    }

    static void clearOther(ItemClick click) {
        SlotStateController state = from(click);
        if (state != null) state.clearOther(click.windowSlot());
    }

    @Nullable State at(int slot) {
        State state = active;
        return state != null && state.slot() == slot
                && (state.seconds() == 0 || state.expiresAt() - clock.getAsLong() > 0) ? state : null;
    }

    boolean isEntry(int slot, @Nullable Object entry) {
        State state = at(slot);
        return state != null && Objects.equals(state.entry(), entry);
    }

    boolean set(int slot, String name, int seconds, @Nullable Object entry) {
        if (slot < 0 || frozen.test(slot)) return false;
        State old = remove();
        long next = ++generation;
        active = new State(slot, name, seconds, next, clock.getAsLong() + seconds * 1_000_000_000L, entry);
        if (seconds > 0) {
            cancelTimer = scheduler.schedule(seconds, () -> {
                State current = active;
                if (current != null && current.generation() == next) clear();
            });
        }
        if (old != null && old.slot() != slot) refresh.accept(old.slot());
        refresh.accept(slot);
        return true;
    }

    void clearOther(int slot) {
        State state = active;
        if (state != null && state.slot() != slot) clear();
    }

    void clear() {
        State state = remove();
        if (state != null) refresh.accept(state.slot());
    }

    void dispose() {
        remove();
    }

    private @Nullable State remove() {
        State state = active;
        active = null;
        if (cancelTimer != null) {
            cancelTimer.run();
            cancelTimer = null;
        }
        return state;
    }
}
