package com.aether.packet.visual;

import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PrivateVisualServiceTest {

    @Test
    void degradesSafelyWithoutPacketEventsAndFallsBackForParticles() {
        var plugin = (Plugin) Proxy.newProxyInstance(
                Plugin.class.getClassLoader(), new Class<?>[]{Plugin.class}, (_, method, _) ->
                        "getName".equals(method.getName()) ? "VisualTest" : null);

        var spawnedCount = new AtomicInteger();
        UUID playerId = UUID.randomUUID();
        var onlinePlayer = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(), new Class<?>[]{Player.class}, (_, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> playerId;
                    case "isOnline" -> true;
                    case "spawnParticle" -> {
                        if (args != null && args.length >= 3 && args[2] instanceof Integer count) {
                            spawnedCount.set(count);
                        }
                        yield null;
                    }
                    default -> null;
                });

        var offlinePlayer = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(), new Class<?>[]{Player.class}, (_, method, _) -> switch (method.getName()) {
                    case "getUniqueId" -> UUID.randomUUID();
                    case "isOnline" -> false;
                    default -> null;
                });

        try (var service = new PrivateVisualService(plugin, null, 0)) {
            // Clamps maxPerViewer >= 1 and tolerates null/offline/absent PacketEvents without throwing
            service.setMaxPerViewer(-5);
            assertDoesNotThrow(() -> service.highlightBlock(onlinePlayer, 1, 64, 2, 20L));
            assertDoesNotThrow(() -> service.highlightBlock(onlinePlayer, (Location) null, 20L));
            assertEquals(0, service.highlightBlocks(onlinePlayer, List.of(new Location(null, 1, 64, 2)), 20L));
            assertDoesNotThrow(() -> service.highlightEntity(offlinePlayer, onlinePlayer, 20L));

            // Private particle falls back to Bukkit Player#spawnParticle and clamps count <= 0 to 1
            service.spawnPrivateParticle(onlinePlayer, Particle.FLAME, new Location(null, 0, 64, 0), 0);
            assertEquals(1, spawnedCount.get());

            service.spawnPrivateParticle(onlinePlayer, Particle.FLAME, new Location(null, 0, 64, 0), 5);
            assertEquals(5, spawnedCount.get());

            // Offline player does not spawn particles
            spawnedCount.set(0);
            service.spawnPrivateParticle(offlinePlayer, Particle.FLAME, new Location(null, 0, 64, 0), 3);
            assertEquals(0, spawnedCount.get());

            assertDoesNotThrow(() -> service.forgetPlayer(playerId));
        }
    }
}
