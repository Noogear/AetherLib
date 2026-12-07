package com.aether.runtime.spatial;

import com.aether.runtime.hub.AetherServiceHub;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class AsyncSpatialEngineTest {

    @Test
    void pendingTeleportAutoExpiresAfterTimeoutAndConfirmsNormally() {
        PluginManager pm = (PluginManager) Proxy.newProxyInstance(
                PluginManager.class.getClassLoader(),
                new Class<?>[]{PluginManager.class},
                (proxy, method, args) -> null
        );
        Server server = (Server) Proxy.newProxyInstance(
                Server.class.getClassLoader(),
                new Class<?>[]{Server.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPluginManager" -> pm;
                    case "getOnlinePlayers" -> List.of();
                    default -> null;
                }
        );
        Plugin owner = (Plugin) Proxy.newProxyInstance(
                Plugin.class.getClassLoader(),
                new Class<?>[]{Plugin.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getServer" -> server;
                    case "isEnabled" -> true;
                    case "getName" -> "TestPlugin";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "TestPlugin";
                    default -> null;
                }
        );
        EntityScheduler scheduler = (EntityScheduler) Proxy.newProxyInstance(
                EntityScheduler.class.getClassLoader(),
                new Class<?>[]{EntityScheduler.class},
                (proxy, method, args) -> null
        );
        UUID playerId = UUID.randomUUID();
        Player player = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "getScheduler" -> scheduler;
                    case "getLocation" -> new org.bukkit.Location(null, 0, 64, 0);
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "TestPlayer";
                    default -> null;
                }
        );

        AsyncSpatialEngine engine = AsyncSpatialEngine.sharedOrLocal(owner);
        try {
            engine.setNettyAvailable(true);
            engine.onJoin(new PlayerJoinEvent(player, (net.kyori.adventure.text.Component) null));
            AsyncSpatialEngine.IngressSlot slot = engine.ingressSlot(playerId);
            assertNotNull(slot);

            long t0 = 1_000_000_000L;
            slot.awaitTeleport(42, t0);
            assertTrue(slot.awaitingTeleport(t0 + TimeUnit.MILLISECONDS.toNanos(500)));
            assertFalse(slot.confirmTeleport(99));
            assertTrue(slot.awaitingTeleport(t0 + TimeUnit.MILLISECONDS.toNanos(1000)));
            assertTrue(slot.confirmTeleport(42));
            assertFalse(slot.awaitingTeleport(t0 + TimeUnit.MILLISECONDS.toNanos(1100)));

            // Unconfirmed teleport must auto-expire after 2s so pose ingress never permanently deadlocks.
            slot.awaitTeleport(77, t0);
            assertTrue(slot.awaitingTeleport(t0 + TimeUnit.MILLISECONDS.toNanos(1500)));
            assertFalse(slot.awaitingTeleport(t0 + TimeUnit.MILLISECONDS.toNanos(2500)));
        } finally {
            AetherServiceHub.closePluginScope(owner);
        }
    }
}
