package com.aether.item;

import org.bukkit.Material;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ItemResolversAndCacheTest {

    @Test
    void vanillaSmeltResolverCachesAndInvalidates() {
        AtomicInteger loads = new AtomicInteger();
        var resolver = new VanillaSmeltResolver(() -> {
            loads.incrementAndGet();
            EnumMap<Material, Material> map = new EnumMap<>(Material.class);
            map.put(Material.RAW_IRON, Material.IRON_INGOT);
            map.put(Material.COBBLESTONE, Material.STONE);
            return map;
        });

        assertEquals(Material.IRON_INGOT, resolver.smeltMaterial(Material.RAW_IRON));
        assertEquals(Material.STONE, resolver.smeltMaterial(Material.COBBLESTONE));
        assertNull(resolver.smeltMaterial(Material.DIAMOND));
        assertNull(resolver.smeltMaterial(Material.AIR));
        assertEquals(1, loads.get());

        resolver.invalidate();
        assertEquals(Material.IRON_INGOT, resolver.smeltMaterial(Material.RAW_IRON));
        assertEquals(2, loads.get());
    }

    @Test
    void materialGroupResolverSupportsGroupsPrefixesSuffixesAirAndCycles() {
        Map<String, List<String>> groups = Map.of(
                "ores", List.of("suffix:_ORE", "ANCIENT_DEBRIS"),
                "special-blocks", List.of("#ores", "prefix:DEEPSLATE_", "#cycle-a"),
                "cycle-a", List.of("#cycle-b", "OBSIDIAN"),
                "cycle-b", List.of("#cycle-a", "CRYING_OBSIDIAN"),
                "empty-air", List.of("air")
        );

        var resolver = MaterialGroupResolver.forBlocks(groups);
        assertTrue(resolver.hasGroup("#ores"));
        assertTrue(resolver.hasGroup("#special_blocks"));
        assertFalse(resolver.hasGroup("#unknown"));

        var oreMatcher = resolver.materialMatcher("#ores");
        assertTrue(oreMatcher.test(Material.IRON_ORE));
        assertTrue(oreMatcher.test(Material.DEEPSLATE_DIAMOND_ORE));
        assertTrue(oreMatcher.test(Material.ANCIENT_DEBRIS));
        assertFalse(oreMatcher.test(Material.STONE));

        var special = resolver.resolve("#special-blocks");
        assertTrue(special.contains(Material.IRON_ORE));
        assertTrue(special.contains(Material.DEEPSLATE_BRICKS));
        assertTrue(special.contains(Material.OBSIDIAN));
        assertTrue(special.contains(Material.CRYING_OBSIDIAN));

        EnumSet<Material> air = resolver.resolve("#empty-air");
        assertTrue(air.contains(Material.AIR));
        assertTrue(air.contains(Material.CAVE_AIR));
        assertFalse(air.contains(Material.STONE));

        assertTrue(resolver.materialMatcher("diamond_block").test(Material.DIAMOND_BLOCK));
        assertFalse(resolver.materialMatcher("diamond_block").test(Material.STONE));
    }

    @Test
    void iconPrototypeCacheLifecycleIsSafeWithoutServer() {
        try (var cache = new IconPrototypeCache()) {
            assertNull(cache.packetCustomIcon(null));
            assertNull(cache.packetCustomIcon("  "));
            assertDoesNotThrow(cache::clear);
        }
    }
}
