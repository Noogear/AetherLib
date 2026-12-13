package com.aether.runtime.notify;

import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * P0-24b regression test: BatchedPlayerNotifier clears offline players and stops cleanly without touching entities.
 */
class BatchedPlayerNotifierCleanupTest {

    @Test
    void clearPlayerAndCloseDropBufferedEntriesSafely() {
        Plugin fakePlugin = (Plugin) Proxy.newProxyInstance(
                Plugin.class.getClassLoader(),
                new Class<?>[]{Plugin.class},
                (_, method, _) -> switch (method.getName()) {
                    case "isEnabled" -> true;
                    case "getName" -> "TestPlugin";
                    default -> null;
                }
        );
        AtomicInteger delivered = new AtomicInteger();
        try (BatchedPlayerNotifier<AtomicInteger> notifier = new BatchedPlayerNotifier<>(
                fakePlugin, AtomicInteger::new, (_, _) -> delivered.incrementAndGet())) {
            UUID p1 = UUID.randomUUID();
            UUID p2 = UUID.randomUUID();
            notifier.accumulate(p1, AtomicInteger::incrementAndGet);
            notifier.accumulate(p2, AtomicInteger::incrementAndGet);
            notifier.clearPlayer(p1);
            assertDoesNotThrow(notifier::flushOnlinePlayers);
            notifier.close();
        }
        assertEquals(0, delivered.get());
    }
}
