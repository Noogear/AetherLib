package com.aether.dialog;

import com.destroystokyo.paper.profile.PlayerProfile;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.key.Key;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ConfigPhaseDialogSupportTest {

    @Test void openMatchesExactKeyOnceAndRejectsReplayAndWrongOwner() {
        var clock = new AtomicLong(1_000_000L);
        var cleanups = new ArrayList<Runnable>();
        var support = new ConfigPhaseDialogSupport(clock::get, (task, _) -> cleanups.add(task), Runnable::run);

        UUID id = UUID.randomUUID();
        var shown = new AtomicInteger();
        var conn = stubConnection(id, shown);
        var otherConn = stubConnection(id, new AtomicInteger());
        var issuedKey = new AtomicReference<Key>();
        var handled = new AtomicInteger();

        support.open(conn, Duration.ofSeconds(30), key -> {
            issuedKey.set(key);
            return null;
        }, (c, _) -> {
            assertSame(conn, c);
            handled.incrementAndGet();
        });

        assertEquals(1, shown.get());
        assertEquals(1, support.activeSessionCount());
        assertEquals("aether_dialog", issuedKey.get().namespace());
        assertTrue(issuedKey.get().value().startsWith("configuration/"));

        assertFalse(support.handleClick(otherConn, issuedKey.get(), null, null));
        assertFalse(support.handleClick(conn, Key.key("other", issuedKey.get().value()), null, null));
        assertFalse(support.handleClick(conn, Key.key("aether_dialog", "configuration/wrong"), null, null));
        assertEquals(0, handled.get());

        assertTrue(support.handleClick(conn, issuedKey.get(), null, null));
        assertEquals(1, handled.get());
        assertEquals(0, support.activeSessionCount());
        assertFalse(support.handleClick(conn, issuedKey.get(), null, null));
        assertEquals(1, handled.get());

        cleanups.forEach(Runnable::run);
        assertEquals(0, support.activeSessionCount());
    }

    @Test void openMultiMatchesSubKeysRespectsExpiryReplacementDisconnectAndValidation() {
        var clock = new AtomicLong(10_000L);
        List<Runnable> cleanups = new ArrayList<>();
        var support = new ConfigPhaseDialogSupport(clock::get, (task, _) -> cleanups.add(task), Runnable::run);

        UUID id = UUID.randomUUID();
        var conn = stubConnection(id, new AtomicInteger());
        var firstPrefix = new AtomicReference<String>();
        var secondPrefix = new AtomicReference<String>();
        var clickedKeys = new ArrayList<Key>();

        support.openMulti(conn, Duration.ofSeconds(5), prefix -> {
            firstPrefix.set(prefix);
            return null;
        }, (_, key, _, _) -> clickedKeys.add(key));

        support.openMulti(conn, Duration.ofSeconds(10), prefix -> {
            secondPrefix.set(prefix);
            return null;
        }, (_, key, _, _) -> clickedKeys.add(key));

        // First cleanup must not evict the replacement session.
        cleanups.getFirst().run();
        assertEquals(1, support.activeSessionCount());
        assertFalse(support.handleClick(conn, Key.key("aether_dialog", firstPrefix.get() + "/ok"), null, null));

        Key acceptKey = Key.key("aether_dialog", secondPrefix.get() + "/accept");
        assertTrue(support.handleClick(conn, acceptKey, null, null));
        assertEquals(List.of(acceptKey), clickedKeys);

        // Expiry rejects clicks after deadline.
        var thirdPrefix = new AtomicReference<String>();
        support.openMulti(conn, Duration.ofSeconds(2), prefix -> {
            thirdPrefix.set(prefix);
            return null;
        }, (_, _, _, _) -> fail("Expired dialog click must not run"));
        clock.addAndGet(Duration.ofSeconds(2).toNanos());
        assertFalse(support.handleClick(conn, Key.key("aether_dialog", thirdPrefix.get()), null, null));

        // Disconnect and close clear active sessions.
        support.forget(id);
        assertEquals(0, support.activeSessionCount());
        support.openMulti(conn, Duration.ofSeconds(5), _ -> null, (_, _, _, _) -> {});
        assertEquals(1, support.activeSessionCount());
        support.close();
        assertEquals(0, support.activeSessionCount());

        // Validation guards.
        var noUuidConn = stubConnection(null, new AtomicInteger());
        assertThrows(IllegalArgumentException.class,
                () -> support.open(noUuidConn, Duration.ofSeconds(5), _ -> null, (_, _) -> {}));
        assertThrows(IllegalArgumentException.class,
                () -> support.open(conn, Duration.ZERO, _ -> null, (_, _) -> {}));
        assertThrows(IllegalArgumentException.class,
                () -> support.open(conn, Duration.ofSeconds(-1), _ -> null, (_, _) -> {}));
        assertThrows(IllegalArgumentException.class,
                () -> support.open(conn, Duration.ofDays(1).plusSeconds(1), _ -> null, (_, _) -> {}));
    }

    private static PlayerConfigurationConnection stubConnection(UUID id, AtomicInteger showCount) {
        PlayerProfile profile = (PlayerProfile) Proxy.newProxyInstance(
                PlayerProfile.class.getClassLoader(),
                new Class<?>[]{PlayerProfile.class},
                (_, method, _) -> switch (method.getName()) {
                    case "getId", "getUniqueId" -> id;
                    default -> null;
                });
        Audience audience = (Audience) Proxy.newProxyInstance(
                Audience.class.getClassLoader(),
                new Class<?>[]{Audience.class},
                (_, method, _) -> {
                    if ("showDialog".equals(method.getName())) {
                        showCount.incrementAndGet();
                        return null;
                    }
                    return null;
                });
        return (PlayerConfigurationConnection) Proxy.newProxyInstance(
                PlayerConfigurationConnection.class.getClassLoader(),
                new Class<?>[]{PlayerConfigurationConnection.class},
                (_, method, _) -> switch (method.getName()) {
                    case "getProfile" -> profile;
                    case "getAudience" -> audience;
                    default -> null;
                });
    }
}
