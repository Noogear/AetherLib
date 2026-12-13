package com.aether.trigger.bus;

import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

/**
 * Thread-local sink passed into {@link EventAdapter#adapt(Object, SignalSink)}.
 * Must not be retained beyond the enclosing {@code adapt} call.
 */
public interface SignalSink {
    void emit(@Nullable Player actor, @Nullable LivingEntity target, double amount, int slotIndex);

    default void emit(@Nullable Player actor, @Nullable LivingEntity target, double amount) {
        emit(actor, target, amount, -1);
    }

    default void emit(@Nullable Player actor, double amount) {
        emit(actor, null, amount, -1);
    }
}
