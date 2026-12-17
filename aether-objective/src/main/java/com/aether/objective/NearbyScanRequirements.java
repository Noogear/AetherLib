package com.aether.objective;

import com.aether.item.CompiledItemMatcher;
import com.aether.item.ItemMatcher;
import com.aether.item.RegistryKeys;
import com.aether.runtime.PaperMaterials;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.tag.TagKey;
import org.bukkit.Bukkit;
import org.bukkit.Fluid;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.EntityType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Parsing, Paper tag lookup, and block/fluid/entity/biome requirement matching helpers
 * for {@link NearbyBlockScanner}.
 */
final class NearbyScanRequirements {

    record BlockRequirement(Predicate<Material> matcher, int count) {}
    record FluidRequirement(Set<String> fluidKeys, int count) {}
    record EntityRequirement(Set<EntityType> types, int count) {}

    private static final Set<Material> WATER_BLOCKS = EnumSet.of(
            Material.WATER, Material.KELP, Material.KELP_PLANT,
            Material.SEAGRASS, Material.TALL_SEAGRASS, Material.BUBBLE_COLUMN
    );

    private static final Map<String, Set<String>> OFFLINE_FLUID_TAGS = Map.of(
            "water", Set.of("minecraft:water", "minecraft:flowing_water"),
            "minecraft:water", Set.of("minecraft:water", "minecraft:flowing_water"),
            "lava", Set.of("minecraft:lava", "minecraft:flowing_lava"),
            "minecraft:lava", Set.of("minecraft:lava", "minecraft:flowing_lava")
    );

    private static final class EntityLookup {
        static final Map<String, EntityType> BY_KEY = build();

        private static Map<String, EntityType> build() {
            var map = new HashMap<String, EntityType>();
            for (EntityType type : EntityType.values()) {
                map.put(RegistryKeys.entityType(type), type);
                map.put(type.name().toLowerCase(Locale.ROOT), type);
            }
            return Map.copyOf(map);
        }
    }

    static final NearbyBlockScanner.TagLookup PAPER_TAGS = new NearbyBlockScanner.TagLookup() {
        @Override
        public Set<Material> blockTag(String tagSpec) {
            String normalized = tagSpec.startsWith("#") ? tagSpec : "#" + tagSpec;
            var matcher = CompiledItemMatcher.compile(List.of(normalized));
            Set<Material> resolved = matcher.resolveFiniteMaterials();
            if (resolved != null && !resolved.isEmpty()) return resolved;
            if (Bukkit.getServer() == null) return Set.of();
            NamespacedKey key = NamespacedKey.fromString(normalized.substring(1).toLowerCase(Locale.ROOT));
            if (key == null) return Set.of();
            var blocks = RegistryAccess.registryAccess().getRegistry(RegistryKey.BLOCK);
            var tagKey = TagKey.create(RegistryKey.BLOCK, key);
            if (!blocks.hasTag(tagKey)) return Set.of();
            var set = EnumSet.noneOf(Material.class);
            for (var entry : blocks.getTag(tagKey)) {
                Material mat = PaperMaterials.fromKey(entry.key());
                if (mat != null) set.add(mat);
            }
            return set.isEmpty() ? Set.of() : Set.copyOf(set);
        }

        @Override
        public Set<String> fluidTagKeys(String tagSpec) {
            Set<Fluid> resolved = ItemMatcher.collectTaggedFluids(tagSpec);
            if (!resolved.isEmpty()) {
                var keys = new LinkedHashSet<String>(resolved.size());
                for (Fluid fluid : resolved) keys.add(RegistryKeys.keyed(fluid));
                return Set.copyOf(keys);
            }
            if (Bukkit.getServer() != null) return Set.of();
            String cleaned = tagSpec.trim().toLowerCase(Locale.ROOT);
            if (cleaned.startsWith("#")) cleaned = cleaned.substring(1);
            return OFFLINE_FLUID_TAGS.getOrDefault(cleaned, Set.of());
        }

        @Override
        public Set<EntityType> entityTag(String tagSpec) {
            if (Bukkit.getServer() == null) return Set.of();
            String cleaned = tagSpec.trim().toLowerCase(Locale.ROOT);
            if (cleaned.startsWith("#")) cleaned = cleaned.substring(1);
            NamespacedKey key = NamespacedKey.fromString(cleaned);
            if (key == null) return Set.of();
            var registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENTITY_TYPE);
            var tagKey = TagKey.create(RegistryKey.ENTITY_TYPE, key);
            if (!registry.hasTag(tagKey)) return Set.of();
            var set = EnumSet.noneOf(EntityType.class);
            for (var entry : registry.getTag(tagKey)) {
                EntityType type = registry.get(entry);
                if (type != null) set.add(type);
            }
            return set.isEmpty() ? Set.of() : Set.copyOf(set);
        }
    };

    private NearbyScanRequirements() {}

    static @Nullable String resolveBlockFluidKey(Block block, Material material) {
        if (material == Material.WATER) {
            BlockData data = block.getBlockData();
            return (data instanceof Levelled levelled && levelled.getLevel() > 0)
                    ? "minecraft:flowing_water" : "minecraft:water";
        }
        if (material == Material.LAVA) {
            BlockData data = block.getBlockData();
            return (data instanceof Levelled levelled && levelled.getLevel() > 0)
                    ? "minecraft:flowing_lava" : "minecraft:lava";
        }
        if (WATER_BLOCKS.contains(material)) return "minecraft:water";
        BlockData data = block.getBlockData();
        return (data instanceof Waterlogged waterlogged && waterlogged.isWaterlogged()) ? "minecraft:water" : null;
    }

    static List<BlockRequirement> parseBlocks(@Nullable Object rawBlocks, @Nullable Object rawTags, NearbyBlockScanner.TagLookup tags) {
        var combined = new LinkedHashMap<String, Integer>();
        collectCounts(rawBlocks, false, combined, "blocks");
        collectCounts(rawTags, true, combined, "material-tags");
        if (combined.isEmpty()) return List.of();

        var compiled = new ArrayList<BlockRequirement>(combined.size());
        for (var entry : combined.entrySet()) {
            String key = entry.getKey();
            int count = entry.getValue();
            if (key.startsWith("#")) {
                Set<Material> resolved = tags.blockTag(key);
                if (!resolved.isEmpty()) {
                    EnumSet<Material> set = EnumSet.copyOf(resolved);
                    compiled.add(new BlockRequirement(set::contains, count));
                    continue;
                }
            }
            var matcher = CompiledItemMatcher.compile(List.of(key));
            if (matcher.isEmpty() || !matcher.hasFiniteMaterialSet()) {
                throw new IllegalArgumentException(
                        (key.startsWith("#") ? "Invalid nearby scan block tag: " : "Invalid nearby scan block: ") + key);
            }
            compiled.add(new BlockRequirement(matcher::matches, count));
        }
        return List.copyOf(compiled);
    }

    static List<FluidRequirement> parseFluids(@Nullable Object rawFluidTags, NearbyBlockScanner.TagLookup tags) {
        var counts = new LinkedHashMap<String, Integer>();
        collectCounts(rawFluidTags, true, counts, "fluid-tags");
        if (counts.isEmpty()) return List.of();
        var compiled = new ArrayList<FluidRequirement>(counts.size());
        for (var entry : counts.entrySet()) {
            Set<String> fluidKeys = tags.fluidTagKeys(entry.getKey());
            if (fluidKeys.isEmpty()) {
                throw new IllegalArgumentException("Unknown or empty nearby scan fluid tag: " + entry.getKey());
            }
            compiled.add(new FluidRequirement(Set.copyOf(fluidKeys), entry.getValue()));
        }
        return List.copyOf(compiled);
    }

    static List<EntityRequirement> parseEntities(@Nullable Object rawEntities, @Nullable Object rawTags, NearbyBlockScanner.TagLookup tags) {
        var combined = new LinkedHashMap<String, Integer>();
        collectCounts(rawEntities, false, combined, "entities");
        collectCounts(rawTags, true, combined, "entity-tags");
        if (combined.isEmpty()) return List.of();

        var compiled = new ArrayList<EntityRequirement>(combined.size());
        for (var entry : combined.entrySet()) {
            String key = entry.getKey();
            int count = entry.getValue();
            if (key.startsWith("#")) {
                Set<EntityType> resolved = tags.entityTag(key);
                if (resolved.isEmpty()) {
                    throw new IllegalArgumentException("Unknown or empty nearby scan entity tag: " + key);
                }
                compiled.add(new EntityRequirement(EnumSet.copyOf(resolved), count));
            } else {
                EntityType type = resolveEntityType(key);
                if (type == null || type == EntityType.PLAYER) {
                    throw new IllegalArgumentException("Invalid nearby scan entity type: " + key);
                }
                compiled.add(new EntityRequirement(EnumSet.of(type), count));
            }
        }
        return List.copyOf(compiled);
    }

    static Set<String> parseBiomes(@Nullable Object rawBiomes) {
        if (rawBiomes == null) return Set.of();
        Collection<?> items = rawBiomes instanceof Collection<?> c ? c : List.of(rawBiomes);
        if (items.isEmpty()) return Set.of();
        var set = new LinkedHashSet<String>(items.size());
        for (Object item : items) {
            if (item == null) continue;
            String s = item.toString().trim().toLowerCase(Locale.ROOT);
            if (s.isEmpty()) continue;
            if (!s.contains(":")) s = "minecraft:" + s;
            if (NamespacedKey.fromString(s) == null) {
                throw new IllegalArgumentException("Invalid nearby scan biome: " + item);
            }
            set.add(s);
        }
        return Set.copyOf(set);
    }

    private static @Nullable EntityType resolveEntityType(String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        EntityType direct = EntityLookup.BY_KEY.get(lower);
        if (direct != null) return direct;
        return lower.contains(":") ? null : EntityLookup.BY_KEY.get("minecraft:" + lower);
    }

    private static void collectCounts(@Nullable Object raw, boolean forceTagPrefix, Map<String, Integer> out, String label) {
        if (raw == null) return;
        if (raw instanceof ConfigurationSection section) raw = section.getValues(false);
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("Nearby scan '" + label + "' must be a map of id -> count");
        }
        for (var entry : map.entrySet()) {
            String key = String.valueOf(entry.getKey()).trim();
            if (key.isEmpty()) throw new IllegalArgumentException("Empty key in nearby scan " + label);
            if (forceTagPrefix && !key.startsWith("#")) key = "#" + key;
            int count = parseInt(entry.getValue(), label + "." + key);
            if (count < 1) throw new IllegalArgumentException("Nearby scan count must be >= 1 for " + key);
            out.merge(key, count, Math::addExact);
        }
    }

    static int parseInt(Object raw, String label) {
        if (raw instanceof Number num) return num.intValue();
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Invalid integer for nearby scan " + label + ": " + raw, invalid);
        }
    }
}
