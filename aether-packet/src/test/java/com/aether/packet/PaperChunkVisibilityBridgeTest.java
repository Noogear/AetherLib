package com.aether.packet;

import com.aether.runtime.hub.AetherServiceHub;
import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import org.bukkit.Chunk;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PaperChunkVisibilityBridgeTest {

    private static Plugin owner() {
        PluginManager pm = (PluginManager) Proxy.newProxyInstance(
                PluginManager.class.getClassLoader(),
                new Class<?>[]{PluginManager.class},
                (proxy, method, args) -> method.getName().equals("isPluginEnabled") ? false : null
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
        return (Plugin) Proxy.newProxyInstance(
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
    }

    @Test
    void sharedIngressRoutesStayOwnedUntilTheRegisteredRouterCloses() {
        Plugin owner = owner();
        try (var first = PacketInteractionRouter.sharedOrLocal(owner, 50, (player, id, sneak, action) -> {});
             var second = PacketInteractionRouter.sharedOrLocal(owner, 50, (player, id, sneak, action) -> {})) {
            var ingress = AetherNettyIngress.sharedOrLocal(owner);
            first.registerEntity(42, "first");
            assertThrows(IllegalArgumentException.class, () -> second.registerEntity(42, "second"));
            assertEquals(1, ingress.routeCount());
            assertEquals("first", first.lookup(42));
            first.close();
            second.registerEntity(42, "second");
            assertEquals("second", second.lookup(42));
            assertEquals(1, ingress.routeCount());
        } finally {
            AetherServiceHub.closePluginScope(owner);
        }
    }

    @Test
    void worldSwitchRemovesSentChunksOnceOnPlayerShard() throws InterruptedException {
        Plugin owner = owner();
        World oldWorld = (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> "world_old";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "world_old";
                    default -> null;
                }
        );
        World newWorld = (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> "world_new";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "world_new";
                    default -> null;
                }
        );
        UUID playerId = UUID.randomUUID();
        Player player = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "getWorld" -> newWorld;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "TestPlayer";
                    default -> null;
                }
        );
        long key = Chunk.getChunkKey(3, -4);
        Chunk oldChunk = (Chunk) Proxy.newProxyInstance(
                Chunk.class.getClassLoader(),
                new Class<?>[]{Chunk.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getWorld" -> oldWorld;
                    case "getChunkKey" -> key;
                    case "getX" -> 3;
                    case "getZ" -> -4;
                    default -> null;
                }
        );

        List<String> events = new ArrayList<>();
        List<Thread> callbackThreads = new ArrayList<>();
        CountDownLatch delivered = new CountDownLatch(2);
        PaperChunkVisibilityBridge bridge = PaperChunkVisibilityBridge.sharedOrLocal(owner);
        try (var ignored = bridge.subscribe(owner, (p, w, k, sent) -> {
            callbackThreads.add(Thread.currentThread());
            events.add(w + ":" + k + ":" + sent);
            delivered.countDown();
        }, id -> {})) {
            bridge.onLoad(new PlayerChunkLoadEvent(oldChunk, player));
            bridge.onWorldChange(new PlayerChangedWorldEvent(player, oldWorld));
            bridge.onUnload(new PlayerChunkUnloadEvent(oldChunk, player));
            assertTrue(delivered.await(5, TimeUnit.SECONDS));
            assertEquals(List.of("world_old:" + key + ":true", "world_old:" + key + ":false"), events);
            assertSame(callbackThreads.get(0), callbackThreads.get(1));
            assertNotSame(Thread.currentThread(), callbackThreads.getFirst());
            assertFalse(bridge.isSent(playerId, "world_old", key));
        } finally {
            AetherServiceHub.closePluginScope(owner);
        }
    }
}
