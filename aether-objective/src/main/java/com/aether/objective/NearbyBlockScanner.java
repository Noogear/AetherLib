package com.aether.objective;

import com.aether.item.RegistryKeys;
import com.aether.objective.NearbyScanRequirements.BlockRequirement;
import com.aether.objective.NearbyScanRequirements.EntityRequirement;
import com.aether.objective.NearbyScanRequirements.FluidRequirement;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/**
 * Folia-safe on-demand nearby block, fluid, entity, and biome scanner shared across
 * Achievements, Challenges, and Quests. Parsing and tag resolution live in {@link NearbyScanRequirements}.
 */
public final class NearbyBlockScanner {

    interface TagLookup {
        Set<Material> blockTag(String tagSpec);
        Set<String> fluidTagKeys(String tagSpec);
        Set<EntityType> entityTag(String tagSpec);

        TagLookup PAPER = NearbyScanRequirements.PAPER_TAGS;
    }

    public record ScanMatch(boolean matched, List<Block> blocksToRemove, List<Entity> entitiesToRemove) {
        public static final ScanMatch FAILED = new ScanMatch(false, List.of(), List.of());

        public ScanMatch {
            blocksToRemove = blocksToRemove == null ? List.of() : List.copyOf(blocksToRemove);
            entitiesToRemove = entitiesToRemove == null ? List.of() : List.copyOf(entitiesToRemove);
        }

        public void applyRemovals() {
            if (!matched) return;
            for (Block block : blocksToRemove) {
                block.setType(Material.AIR, false);
            }
            for (Entity entity : entitiesToRemove) {
                if (!(entity instanceof Player) && entity.isValid() && !entity.isDead()) {
                    entity.remove();
                }
            }
        }
    }

    private static final BiFunction<World, Location, @Nullable String> PAPER_BIOME_RESOLVER = (world, loc) -> {
        Biome biome = world.getBiome(loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
        return biome == null ? null : RegistryKeys.biome(biome);
    };

    private final int radius;
    private final boolean ownIslandOnly;
    private final boolean removeBlocks;
    private final boolean removeEntities;
    private final List<BlockRequirement> blockRequirements;
    private final List<FluidRequirement> fluidRequirements;
    private final List<EntityRequirement> entityRequirements;
    private final Set<String> biomes;
    private final Supplier<@Nullable NearbyScanPolicy> policySupplier;
    private final BiFunction<World, Location, @Nullable String> biomeKeyResolver;

    public NearbyBlockScanner(ObjectiveSpec spec) {
        this(spec.params(), TagLookup.PAPER, NearbyScanPolicy::find, PAPER_BIOME_RESOLVER);
    }

    public NearbyBlockScanner(Map<String, ?> params) {
        this(params, TagLookup.PAPER, NearbyScanPolicy::find, PAPER_BIOME_RESOLVER);
    }

    NearbyBlockScanner(Map<String, ?> params, TagLookup tags, Supplier<@Nullable NearbyScanPolicy> policySupplier,
                       BiFunction<World, Location, @Nullable String> biomeKeyResolver) {
        Objects.requireNonNull(params, "params");
        Objects.requireNonNull(tags, "tags");
        this.policySupplier = Objects.requireNonNull(policySupplier, "policySupplier");
        this.biomeKeyResolver = Objects.requireNonNull(biomeKeyResolver, "biomeKeyResolver");

        Object rawRadius = params.get("radius");
        this.radius = rawRadius == null ? 8 : NearbyScanRequirements.parseInt(rawRadius, "radius");
        if (radius < 1 || radius > 16) {
            throw new IllegalArgumentException("Nearby scan radius must be in [1, 16]: " + radius);
        }
        this.ownIslandOnly = Boolean.TRUE.equals(params.get("own-island-only"));
        this.removeBlocks = Boolean.TRUE.equals(params.get("remove-blocks"));
        this.removeEntities = Boolean.TRUE.equals(params.get("remove-entities"));

        this.blockRequirements = NearbyScanRequirements.parseBlocks(params.get("blocks"), params.get("material-tags"), tags);
        this.fluidRequirements = NearbyScanRequirements.parseFluids(params.get("fluid-tags"), tags);
        this.entityRequirements = NearbyScanRequirements.parseEntities(params.get("entities"), params.get("entity-tags"), tags);
        this.biomes = NearbyScanRequirements.parseBiomes(params.get("biomes"));

        if (blockRequirements.isEmpty() && fluidRequirements.isEmpty()
                && entityRequirements.isEmpty() && biomes.isEmpty()) {
            throw new IllegalArgumentException(
                    "Nearby scan requires at least one of blocks, material-tags, fluid-tags, entities, entity-tags, or biomes");
        }
    }

    public static NearbyBlockScanner resolve(ObjectiveSpec spec, @Nullable Map<ObjectiveSpec, NearbyBlockScanner> cache) {
        if (cache != null) {
            NearbyBlockScanner existing = cache.get(spec);
            if (existing != null) return existing;
        }
        return new NearbyBlockScanner(spec);
    }

    public boolean consumesWorld() { return removeBlocks || removeEntities; }
    public boolean matches(Player player) { return scan(player, Set.of(), Set.of()).matched(); }

    public boolean matchesAndApply(Player player) {
        ScanMatch result = scan(player, Set.of(), Set.of());
        if (!result.matched()) return false;
        result.applyRemovals();
        return true;
    }

    public ScanMatch scan(Player player) { return scan(player, Set.of(), Set.of()); }

    public ScanMatch scan(Player player, Set<Block> excludedBlocks, Set<Entity> excludedEntities) {
        Objects.requireNonNull(player, "player");
        Location origin = player.getLocation();
        World world = origin == null ? null : origin.getWorld();
        if (world == null) return ScanMatch.FAILED;

        NearbyScanPolicy policy = ownIslandOnly ? policySupplier.get() : null;
        if (ownIslandOnly && policy == null) return ScanMatch.FAILED;

        if (!biomes.isEmpty()) {
            if (policy != null && !policy.allowLocation(player, origin)) return ScanMatch.FAILED;
            String biomeKey = biomeKeyResolver.apply(world, origin);
            if (biomeKey == null || !biomes.contains(biomeKey.toLowerCase(Locale.ROOT))) return ScanMatch.FAILED;
        }

        List<Block> matchedBlocks = removeBlocks ? new ArrayList<>() : List.of();
        if (!blockRequirements.isEmpty() || !fluidRequirements.isEmpty()) {
            if (!scanBlocksAndFluids(player, world, origin, policy, excludedBlocks, matchedBlocks)) {
                return ScanMatch.FAILED;
            }
        }

        List<Entity> matchedEntities = removeEntities ? new ArrayList<>() : List.of();
        if (!entityRequirements.isEmpty()) {
            if (!scanEntities(player, world, origin, policy, excludedEntities, matchedEntities)) {
                return ScanMatch.FAILED;
            }
        }

        return new ScanMatch(true, matchedBlocks, matchedEntities);
    }

    private boolean scanBlocksAndFluids(
            Player player, World world, Location origin, @Nullable NearbyScanPolicy policy,
            Set<Block> excludedBlocks, List<Block> matchedBlocks
    ) {
        int[] remBlocks = new int[blockRequirements.size()];
        int neededBlocks = remBlocks.length;
        for (int i = 0; i < remBlocks.length; i++) remBlocks[i] = blockRequirements.get(i).count();

        int[] remFluids = new int[fluidRequirements.size()];
        int neededFluids = remFluids.length;
        for (int i = 0; i < remFluids.length; i++) remFluids[i] = fluidRequirements.get(i).count();

        int lowX = origin.getBlockX() - radius;
        int highX = origin.getBlockX() + radius;
        int lowZ = origin.getBlockZ() - radius;
        int highZ = origin.getBlockZ() + radius;
        int lowY = Math.max(world.getMinHeight(), origin.getBlockY() - radius);
        int highY = Math.min(world.getMaxHeight() - 1, origin.getBlockY() + radius);
        boolean checkRegion = Bukkit.getServer() != null;

        for (int cx = lowX >> 4; cx <= highX >> 4; cx++) {
            for (int cz = lowZ >> 4; cz <= highZ >> 4; cz++) {
                if (checkRegion && !Bukkit.isOwnedByCurrentRegion(world, cx, cz)) continue;
                if (!world.isChunkLoaded(cx, cz)) continue;
                int startX = Math.max(lowX, cx << 4);
                int endX = Math.min(highX, (cx << 4) + 15);
                int startZ = Math.max(lowZ, cz << 4);
                int endZ = Math.min(highZ, (cz << 4) + 15);
                for (int x = startX; x <= endX; x++) {
                    for (int z = startZ; z <= endZ; z++) {
                        for (int y = lowY; y <= highY; y++) {
                            Block block = world.getBlockAt(x, y, z);
                            if (excludedBlocks != null && excludedBlocks.contains(block)) continue;
                            Material material = block.getType();
                            boolean consumed = false;
                            if (neededBlocks > 0) {
                                for (int i = 0; i < remBlocks.length; i++) {
                                    if (remBlocks[i] == 0) continue;
                                    if (!blockRequirements.get(i).matcher().test(material)) continue;
                                    if (policy != null && !policy.allowBlock(player, block)) break;
                                    if (removeBlocks) matchedBlocks.add(block);
                                    if (--remBlocks[i] == 0) neededBlocks--;
                                    consumed = true;
                                    break;
                                }
                            }
                            if (!consumed && neededFluids > 0) {
                                String fluidKey = NearbyScanRequirements.resolveBlockFluidKey(block, material);
                                if (fluidKey != null) {
                                    for (int i = 0; i < remFluids.length; i++) {
                                        if (remFluids[i] == 0) continue;
                                        if (!fluidRequirements.get(i).fluidKeys().contains(fluidKey)) continue;
                                        if (policy != null && !policy.allowBlock(player, block)) break;
                                        if (removeBlocks) matchedBlocks.add(block);
                                        if (--remFluids[i] == 0) neededFluids--;
                                        break;
                                    }
                                }
                            }
                            if (neededBlocks == 0 && neededFluids == 0) return true;
                        }
                    }
                }
            }
        }
        return neededBlocks == 0 && neededFluids == 0;
    }

    private boolean scanEntities(
            Player player, World world, Location origin, @Nullable NearbyScanPolicy policy,
            Set<Entity> excludedEntities, List<Entity> matchedEntities
    ) {
        int[] remEntities = new int[entityRequirements.size()];
        int needed = remEntities.length;
        for (int i = 0; i < remEntities.length; i++) remEntities[i] = entityRequirements.get(i).count();

        Collection<Entity> nearby = world.getNearbyEntities(origin, radius, radius, radius);
        if (nearby == null || nearby.isEmpty()) return false;
        boolean checkRegion = Bukkit.getServer() != null;

        for (Entity entity : nearby) {
            if (entity == null || entity instanceof Player || entity.isDead() || !entity.isValid()) continue;
            if (excludedEntities != null && excludedEntities.contains(entity)) continue;
            if (checkRegion && !Bukkit.isOwnedByCurrentRegion(entity)) continue;
            EntityType type = entity.getType();
            if (type == null) continue;
            for (int i = 0; i < remEntities.length; i++) {
                if (remEntities[i] == 0) continue;
                if (!entityRequirements.get(i).types().contains(type)) continue;
                if (policy != null && !policy.allowEntity(player, entity)) break;
                if (removeEntities) matchedEntities.add(entity);
                if (--remEntities[i] == 0 && --needed == 0) return true;
                break;
            }
        }
        return needed == 0;
    }

    static @Nullable String resolveBlockFluidKey(Block block, Material material) {
        return NearbyScanRequirements.resolveBlockFluidKey(block, material);
    }
}
