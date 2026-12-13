package com.aether.trigger.bus;

import com.aether.runtime.TypedKey;
import org.bukkit.event.Cancellable;
import org.jetbrains.annotations.Nullable;

/** An event write capability valid only during synchronous non-MONITOR dispatch on the originating thread. */
public final class EventMutation {
    public static final TypedKey<EventMutation> KEY = TypedKey.of("trigger.event_mutation", EventMutation.class);

    private @Nullable Thread owner;
    private @Nullable Cancellable event;

    EventMutation() {}

    EventMutation(Cancellable event) {
        arm(event);
    }

    void arm(Cancellable event) {
        this.owner = Thread.currentThread();
        this.event = event;
    }

    public boolean cancel() {
        if (event == null || Thread.currentThread() != owner) return false;
        event.setCancelled(true);
        return true;
    }

    void expire() {
        event = null;
        owner = null;
    }
}
