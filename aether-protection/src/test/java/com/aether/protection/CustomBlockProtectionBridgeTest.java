package com.aether.protection;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomBlockProtectionBridgeTest {

    public static final class FakeLocationEvent {
        private final Player p;
        private final Location loc;

        FakeLocationEvent(Player p, Location loc) {
            this.p = p;
            this.loc = loc;
        }

        public Player getPlayer() {
            return p;
        }

        public Location getLocation() {
            return loc;
        }
    }

    public static final class FakeBlockEvent {
        private final Player p;
        private final Block block;

        FakeBlockEvent(Player p, Block block) {
            this.p = p;
            this.block = block;
        }

        public Player player() {
            return p;
        }

        public Block bukkitBlock() {
            return block;
        }
    }

    public static final class FakeEntityEvent {
        private final Entity entity;

        FakeEntityEvent(Entity entity) {
            this.entity = entity;
        }

        public Entity getBaseEntity() {
            return entity;
        }
    }

    @Test
    void extractsPlayerAndLocationsAcrossEventShapesWithCachedHandles() {
        Player player = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> null
        );
        World world = (World) Proxy.newProxyInstance(
                World.class.getClassLoader(),
                new Class<?>[]{World.class},
                (proxy, method, args) -> null
        );
        Location expected = new Location(world, 10, 64, -5);
        Block block = (Block) Proxy.newProxyInstance(
                Block.class.getClassLoader(),
                new Class<?>[]{Block.class},
                (proxy, method, args) -> "getLocation".equals(method.getName()) ? expected : null
        );
        Entity entity = (Entity) Proxy.newProxyInstance(
                Entity.class.getClassLoader(),
                new Class<?>[]{Entity.class},
                (proxy, method, args) -> "getLocation".equals(method.getName()) ? expected : null
        );

        FakeLocationEvent ev1 = new FakeLocationEvent(player, expected);
        assertSame(player, CustomBlockProtectionBridge.extractPlayer(ev1));
        assertSame(expected, CustomBlockProtectionBridge.extractLocation(ev1));

        FakeBlockEvent ev2 = new FakeBlockEvent(player, block);
        assertSame(player, CustomBlockProtectionBridge.extractPlayer(ev2));
        assertSame(expected, CustomBlockProtectionBridge.extractLocation(ev2));

        FakeEntityEvent ev3 = new FakeEntityEvent(entity);
        assertSame(expected, CustomBlockProtectionBridge.extractLocation(ev3));
    }

    @Test
    void defaultEventsCoverMajorCustomBlockPluginsWithPluginNames() {
        assertEquals(20, CustomBlockProtectionBridge.DEFAULT_EVENTS.size());
        assertEquals("CraftEngine", CustomBlockProtectionBridge.DEFAULT_EVENTS.get(0).pluginName());
        assertTrue(CustomBlockProtectionBridge.DEFAULT_EVENTS.stream().anyMatch(e -> "CraftEngine".equals(e.pluginName())));
        assertTrue(CustomBlockProtectionBridge.DEFAULT_EVENTS.stream().anyMatch(e -> "ItemsAdder".equals(e.pluginName())));
        assertTrue(CustomBlockProtectionBridge.DEFAULT_EVENTS.stream().anyMatch(e -> "Nexo".equals(e.pluginName())));
        assertTrue(CustomBlockProtectionBridge.DEFAULT_EVENTS.stream().anyMatch(e -> "Oraxen".equals(e.pluginName())));
        assertNotNull(CustomBlockProtectionBridge.DEFAULT_EVENTS.get(0).action());
    }
}
