package com.aether.runtime;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * P0-24 regression test: PaperRuntime.callEventAsync handles null plugin cleanly without throwing.
 */
class PaperRuntimeAsyncEventTest {

    private static final class DummyEvent extends Event {
        private static final HandlerList HANDLERS = new HandlerList();
        DummyEvent() { super(true); }
        @Override public HandlerList getHandlers() { return HANDLERS; }
        public static HandlerList getHandlerList() { return HANDLERS; }
    }

    @Test
    void callEventAsyncWithoutServerIsSafeNoOp() {
        AtomicBoolean invoked = new AtomicBoolean(false);
        assertDoesNotThrow(() -> PaperRuntime.callEventAsync(null, () -> {
            invoked.set(true);
            return new DummyEvent();
        }));
        assertFalse(invoked.get(), "No-op when Bukkit server is not running");
    }
}
