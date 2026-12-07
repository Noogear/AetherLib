package com.aether.world;

import com.aether.world.schematic.SpongeSchematicCodec;
import com.aether.world.schematic.SchematicBlockEntityCodec;
import static com.aether.world.schematic.SchematicBlockEntityCodec.asInt;
import static com.aether.world.schematic.SchematicBlockEntityCodec.parseDyeColor;
import static com.aether.world.schematic.SchematicBlockEntityCodec.matchMaterial;
import com.aether.world.schematic.SnbtCodec;


import com.aether.runtime.scheduler.AetherScheduler;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.aether.world.api.ChunkWipeOptions;
import com.aether.world.api.BiomeFillOptions;
import com.aether.world.api.BiomeFillResult;
import com.aether.world.api.BlockCountResult;
import com.aether.world.api.BulkBlockPlan;
import com.aether.world.backend.PaperReflectiveBridge;
import com.aether.world.backend.PaperReflectiveWorldOps;
import com.aether.world.backend.ClientChunkRefresher;
import com.aether.world.backend.PurePaperApiWorldOps;
import com.aether.world.dispatch.RegionChunkDispatcher;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.block.Banner;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.block.Sign;
import org.bukkit.block.Skull;
import org.bukkit.block.TrialSpawner;
import org.bukkit.block.banner.Pattern;
import org.bukkit.block.banner.PatternType;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.sign.Side;
import org.bukkit.block.spawner.SpawnRule;
import org.bukkit.block.spawner.SpawnerEntry;
import org.bukkit.block.structure.StructureRotation;
import org.bukkit.entity.EntitySnapshot;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootTable;
import org.bukkit.plugin.Plugin;
import org.bukkit.spawner.TrialSpawnerConfiguration;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Folia-native world engine:
 * <ul>
 *   <li>Reads Sponge {@code .schem} (v2/v3) files including air voxels, biomes, rich block entities
 *       (containers with DataComponents, signs with placeholders, spawners, trial spawners, banners, textured skulls),
 *       and entities via Paper {@link EntitySnapshot} / SNBT conversion.</li>
 *   <li>Rotates both coordinates and {@link BlockData} orientations, clips to optional island bounds,
 *       pre-computes block counts, and executes two-phase chunk-bucketed pasting with time-budget yielding.</li>
 *   <li>Dispatches each chunk via {@code world.getChunkAtAsync} so cross-region schematics execute safely
 *       on each chunk's owning Folia region thread.</li>
 * </ul>
 */
public final class AetherWorldEngine  {

    public record PreviewBlock(int dx, int dy, int dz, String blockData) {}

    private final PaperRegionOps regionOps = new PaperRegionOps(this);

    record CachedSchematic(
            FileTime lastModified,
            SpongeSchematicCodec.ParsedSchematic parsed,
            Map<String, Integer> blockCounts
    ) {
    }

    private record PlacedVoxel(int worldX, int worldY, int worldZ, BlockData blockData) {
    }

    private record PlacedBlockEntity(int worldX, int worldY, int worldZ, String id, Map<String, Object> nbt) {
    }

    record PlacedEntity(double worldX, double worldY, double worldZ, String id, Map<String, Object> nbt) {
    }

    private record PlacedBiome(int worldX, int worldY, int worldZ, Biome biome) {
    }

    private record ChunkBucket(
            List<PlacedVoxel> solidVoxels,
            List<PlacedVoxel> attachedVoxels,
            List<PlacedBlockEntity> blockEntities,
            List<PlacedEntity> entities,
            List<PlacedBiome> biomes
    ) {
        ChunkBucket() {
            this(new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        }

        boolean hasPhase2Work() {
            return !attachedVoxels.isEmpty() || !blockEntities.isEmpty() || !entities.isEmpty();
        }
    }

    final Plugin plugin;
    final @Nullable AetherScheduler scheduler;
    final java.util.concurrent.Executor compute;
    final int chunksPerTick;
    final int pasteTimeBudgetMs;
    final Cache<Path, CachedSchematic> cache;

    final WorldEngineConfig config;
    final RegionChunkDispatcher dispatcher;
    private final PaperReflectiveBridge bridge;
    final PaperReflectiveWorldOps reflectiveOps;

    public AetherWorldEngine(Plugin plugin, java.util.concurrent.Executor compute, WorldEngineConfig config) {
        this.plugin = plugin;
        this.scheduler = plugin != null ? new AetherScheduler(plugin) : null;
        this.compute = compute;
        this.config = config;
        this.dispatcher = new RegionChunkDispatcher(scheduler);
        this.bridge = new PaperReflectiveBridge(config.mode() != WorldEngineConfig.Mode.COMPATIBLE);
        this.reflectiveOps = new PaperReflectiveWorldOps(bridge, scheduler);
        this.chunksPerTick = Math.max(1, config.writeChunksPerTick());
        this.pasteTimeBudgetMs = Math.max(0, config.writeTimeBudgetMs());
        int cap = Math.max(1, config.schematicCacheSize());
        this.cache = Caffeine.newBuilder().maximumSize(cap).build();
    }

    public CompletableFuture<BiomeFillResult> fillBiomes(World world, BiomeFillOptions options) {
        if (options.maxY() < world.getMinHeight() || options.minY() >= world.getMaxHeight()) {
            return CompletableFuture.completedFuture(new BiomeFillResult(engineId(), Set.of(), 0));
        }
        long start = System.nanoTime();
        List<Long> chunks = new ArrayList<>();
        for (int x = options.minX() >> 4; x <= options.maxX() >> 4; x++) {
            for (int z = options.minZ() >> 4; z <= options.maxZ() >> 4; z++) {
                chunks.add(com.aether.runtime.spatial.BlockPos.packChunkKey(x, z));
            }
        }
        Set<Long> affected = java.util.concurrent.ConcurrentHashMap.newKeySet();
        AtomicInteger accelerated = new AtomicInteger();
        return dispatcher.dispatch(world, chunks, chunksPerTick, pasteTimeBudgetMs, options.onlyLoaded(),
                options.generateMissing(), chunk -> {
                    if (reflectiveOps.fillBiomes(chunk, options)) {
                        accelerated.incrementAndGet();
                    } else {
                        PurePaperApiWorldOps.fillBiomes(chunk, options);
                    }
                    affected.add(com.aether.runtime.spatial.BlockPos.packChunkKey(chunk.getX(), chunk.getZ()));
                    if (options.refreshClients()) {
                        ClientChunkRefresher.refreshLoadedChunkOnOwningThread(world, chunk);
                    }
                    return CompletableFuture.completedFuture(null);
                }).thenApply(ignored -> new BiomeFillResult(backendFor(accelerated.get(), affected.size()), affected,
                        (System.nanoTime() - start) / 1_000_000L));
    }

    public WorldEngineDiagnostics diagnostics() {
        return bridge.diagnostics();
    }

    private static String backendFor(int accelerated, int total) {
        return accelerated == 0 ? "paper-api" : accelerated == total ? "paper-reflective" : "mixed";
    }

    public CompletableFuture<BlockCountResult> countBlocks(World world, Collection<Long> chunkKeys,
                                                            boolean onlyLoaded) {
        long start = System.nanoTime();
        var counts = new java.util.concurrent.ConcurrentHashMap<Material, Long>();
        AtomicInteger count = new AtomicInteger();
        AtomicInteger accelerated = new AtomicInteger();
        return dispatcher.dispatch(world, new LinkedHashSet<>(chunkKeys), chunksPerTick, pasteTimeBudgetMs,
                onlyLoaded, false, chunk -> {
                    var local = reflectiveOps.countBlocks(chunk);
                    if (local == null) {
                        local = PurePaperApiWorldOps.countBlocks(chunk);
                    } else {
                        accelerated.incrementAndGet();
                    }
                    local.forEach((material, amount) -> counts.merge(material, amount, Long::sum));
                    count.incrementAndGet();
                    return CompletableFuture.completedFuture(null);
                }).thenApply(ignored -> new BlockCountResult(backendFor(accelerated.get(), count.get()), counts,
                        count.get(), (System.nanoTime() - start) / 1_000_000L));
    }

    public CompletableFuture<PasteResult> bulkSet(World world, BulkBlockPlan plan) {
        long start = System.nanoTime();
        Map<Long, ChunkBucket> buckets = new LinkedHashMap<>();
        for (var block : plan.blocks()) {
            validateY(world, block.y());
            var bucket = buckets.computeIfAbsent(com.aether.runtime.spatial.BlockPos.packChunkKey(
                    block.x() >> 4, block.z() >> 4), ignored -> new ChunkBucket());
            var target = block.data().getMaterial().isSolid() || block.data().getMaterial().isAir()
                    ? bucket.solidVoxels() : bucket.attachedVoxels();
            target.add(new PlacedVoxel(block.x(), block.y(), block.z(), block.data()));
        }
        for (var state : plan.blockEntities()) {
            validateY(world, state.y());
            buckets.computeIfAbsent(com.aether.runtime.spatial.BlockPos.packChunkKey(state.x() >> 4, state.z() >> 4),
                    ignored -> new ChunkBucket()).blockEntities().add(
                            new PlacedBlockEntity(state.x(), state.y(), state.z(), state.id(), state.nbt()));
        }
        for (var entity : plan.entities()) {
            if (!Double.isFinite(entity.x()) || !Double.isFinite(entity.y()) || !Double.isFinite(entity.z())) {
                throw new IllegalArgumentException("Invalid entity coordinates");
            }
            validateY(world, (int) Math.floor(entity.y()));
            buckets.computeIfAbsent(com.aether.runtime.spatial.BlockPos.packChunkKey(
                    (int) Math.floor(entity.x()) >> 4, (int) Math.floor(entity.z()) >> 4),
                    ignored -> new ChunkBucket()).entities().add(
                            new PlacedEntity(entity.x(), entity.y(), entity.z(), entity.id(), entity.nbt()));
        }
        var affected = new LinkedHashSet<Long>();
        CompletableFuture<Void> biomes = CompletableFuture.completedFuture(null);
        for (BiomeFillOptions fill : plan.biomes()) {
            biomes = biomes.thenCompose(ignored -> fillBiomes(world, fill).thenAccept(result ->
                    affected.addAll(result.affectedChunks())));
        }
        return biomes.thenCompose(ignored -> executePastePlan(world, SchematicPasteOptions.DEFAULT,
                new PastePlan(buckets, null, Map.of(), null), start)).thenApply(result -> {
            affected.addAll(result.affectedChunks());
            return new PasteResult(result.blocksPlaced(), result.entitiesSpawned(), result.elapsedMillis(),
                    affected, null, result.blockCounts(), result.pastedBounds());
        });
    }

    private static void validateY(World world, int y) {
        if (y < world.getMinHeight() || y >= world.getMaxHeight()) {
            throw new IllegalArgumentException("Block height is outside the world: " + y);
        }
    }

    public String engineId() {
        return diagnostics().backendId();
    }

    public boolean isFoliaSafe() {
        return true;
    }

    public CompletableFuture<PasteResult> paste(
            Path schematicFile,
            World world,
            int originX,
            int originY,
            int originZ,
            SchematicPasteOptions options
    ) {
        long startNano = System.nanoTime();
        SchematicPasteOptions opts = options != null ? options : SchematicPasteOptions.DEFAULT;
        StructureRotation structRot = toStructureRotation(opts.rotationDegrees());
        SchematicPasteOptions.ClipBounds bounds = opts.bounds();

        return CompletableFuture.supplyAsync(() -> {
            CachedSchematic cached = loadCachedSchematic(schematicFile);
            SpongeSchematicCodec.ParsedSchematic parsed = cached.parsed();
            Map<String, BlockData> blockDataCache = new HashMap<>();
            Map<Long, ChunkBucket> byChunk = new LinkedHashMap<>();
            int[] bedrockAnchor = null;
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;

            for (SpongeSchematicCodec.Voxel voxel : parsed.nonAirVoxels()) {
                int[] rot = rotate(voxel.dx(), voxel.dz(), opts.rotationDegrees());
                int wx = originX + rot[0];
                int wy = originY + voxel.dy();
                int wz = originZ + rot[1];
                if (wy < world.getMinHeight() || wy >= world.getMaxHeight()) {
                    continue;
                }
                if (bounds != null && !bounds.contains(wx, wy, wz)) {
                    continue;
                }
                if (bedrockAnchor == null && "minecraft:bedrock".equals(voxel.blockDataString())) {
                    bedrockAnchor = new int[]{rot[0], voxel.dy(), rot[1]};
                }
                BlockData bd = blockDataCache.computeIfAbsent(voxel.blockDataString(), s -> {
                    try {
                        BlockData created = Bukkit.createBlockData(s);
                        if (structRot != StructureRotation.NONE) {
                            created = created.clone();
                            created.rotate(structRot);
                        }
                        return created;
                    } catch (IllegalArgumentException ex) {
                        return null;
                    }
                });
                if (bd == null) {
                    continue;
                }
                minX = Math.min(minX, wx);
                minY = Math.min(minY, wy);
                minZ = Math.min(minZ, wz);
                maxX = Math.max(maxX, wx);
                maxY = Math.max(maxY, wy);
                maxZ = Math.max(maxZ, wz);
                long chunkKey = com.aether.runtime.spatial.BlockPos.packChunkKey(wx >> 4, wz >> 4);
                ChunkBucket bucket = byChunk.computeIfAbsent(chunkKey, k -> new ChunkBucket());
                if (!bd.getMaterial().isSolid() && bd.getMaterial() != Material.AIR) {
                    bucket.attachedVoxels().add(new PlacedVoxel(wx, wy, wz, bd));
                } else {
                    bucket.solidVoxels().add(new PlacedVoxel(wx, wy, wz, bd));
                }
            }

            if (!opts.ignoreAir() && !parsed.airVoxels().isEmpty()) {
                BlockData airData = Material.AIR.createBlockData();
                for (SpongeSchematicCodec.Voxel air : parsed.airVoxels()) {
                    int[] rot = rotate(air.dx(), air.dz(), opts.rotationDegrees());
                    int wx = originX + rot[0];
                    int wy = originY + air.dy();
                    int wz = originZ + rot[1];
                    if (wy < world.getMinHeight() || wy >= world.getMaxHeight()) {
                        continue;
                    }
                    if (bounds != null && !bounds.contains(wx, wy, wz)) {
                        continue;
                    }
                    minX = Math.min(minX, wx);
                    minY = Math.min(minY, wy);
                    minZ = Math.min(minZ, wz);
                    maxX = Math.max(maxX, wx);
                    maxY = Math.max(maxY, wy);
                    maxZ = Math.max(maxZ, wz);
                    long chunkKey = com.aether.runtime.spatial.BlockPos.packChunkKey(wx >> 4, wz >> 4);
                    byChunk.computeIfAbsent(chunkKey, k -> new ChunkBucket())
                            .solidVoxels().add(new PlacedVoxel(wx, wy, wz, airData));
                }
            }

            for (SpongeSchematicCodec.ParsedBlockEntity be : parsed.blockEntities()) {
                int[] rot = rotate(be.dx(), be.dz(), opts.rotationDegrees());
                int wx = originX + rot[0];
                int wy = originY + be.dy();
                int wz = originZ + rot[1];
                if (wy < world.getMinHeight() || wy >= world.getMaxHeight()) {
                    continue;
                }
                if (bounds != null && !bounds.contains(wx, wy, wz)) {
                    continue;
                }
                long chunkKey = com.aether.runtime.spatial.BlockPos.packChunkKey(wx >> 4, wz >> 4);
                byChunk.computeIfAbsent(chunkKey, k -> new ChunkBucket())
                        .blockEntities().add(new PlacedBlockEntity(wx, wy, wz, be.id(), be.nbt()));
            }

            if (opts.copyEntities()) {
                for (SpongeSchematicCodec.ParsedEntity ent : parsed.entities()) {
                    double[] rot = rotateDouble(ent.dx(), ent.dz(), opts.rotationDegrees());
                    double wx = originX + rot[0];
                    double wy = originY + ent.dy();
                    double wz = originZ + rot[1];
                    if (wy < world.getMinHeight() || wy >= world.getMaxHeight()) {
                        continue;
                    }
                    int bx = (int) Math.floor(wx);
                    int bz = (int) Math.floor(wz);
                    if (bounds != null && !bounds.contains(bx, (int) Math.floor(wy), bz)) {
                        continue;
                    }
                    long chunkKey = com.aether.runtime.spatial.BlockPos.packChunkKey(bx >> 4, bz >> 4);
                    byChunk.computeIfAbsent(chunkKey, k -> new ChunkBucket())
                            .entities().add(new PlacedEntity(wx, wy, wz, ent.id(), ent.nbt()));
                }
            }

            if (opts.copyBiomes() && !parsed.biomes().isEmpty()) {
                Map<String, Biome> biomeCache = new HashMap<>();
                for (SpongeSchematicCodec.ParsedBiome pb : parsed.biomes()) {
                    int[] rot = rotate(pb.dx(), pb.dz(), opts.rotationDegrees());
                    int wx = originX + rot[0];
                    int wz = originZ + rot[1];
                    int wy = pb.dy() == Integer.MIN_VALUE ? Integer.MIN_VALUE : originY + pb.dy();
                    if (wy != Integer.MIN_VALUE && (wy < world.getMinHeight() || wy >= world.getMaxHeight())) {
                        continue;
                    }
                    if (bounds != null && (wy != Integer.MIN_VALUE ? !bounds.contains(wx, wy, wz) : !bounds.contains(wx, wz))) {
                        continue;
                    }
                    Biome biome = biomeCache.computeIfAbsent(pb.biomeKey(), AetherWorldEngine::matchBiome);
                    if (biome == null) {
                        continue;
                    }
                    long chunkKey = com.aether.runtime.spatial.BlockPos.packChunkKey(wx >> 4, wz >> 4);
                    byChunk.computeIfAbsent(chunkKey, k -> new ChunkBucket())
                            .biomes().add(new PlacedBiome(wx, wy, wz, biome));
                }
            }

            PasteResult.PasteBounds pastedBounds = (minX <= maxX && minY <= maxY && minZ <= maxZ)
                    ? new PasteResult.PasteBounds(minX, minY, minZ, maxX, maxY, maxZ)
                    : null;
            return new PastePlan(byChunk, bedrockAnchor, cached.blockCounts(), pastedBounds);
        }, compute).thenCompose(plan -> executePastePlan(world, opts, plan, startNano));
    }

    private CompletableFuture<PasteResult> executePastePlan(World world, SchematicPasteOptions opts, PastePlan plan,
                                                           long startNano) {
        Map<Long, ChunkBucket> byChunk = plan.byChunk();
        if (byChunk.isEmpty()) {
            return CompletableFuture.completedFuture(new PasteResult(
                    0, 0, (System.nanoTime() - startNano) / 1_000_000L,
                    Set.of(), plan.anchorOffset(), plan.blockCounts(), plan.pastedBounds()));
        }
        Set<Long> affectedChunks = Collections.unmodifiableSet(new LinkedHashSet<>(byChunk.keySet()));
        AtomicInteger totalPlaced = new AtomicInteger(0);
        AtomicInteger totalEntities = new AtomicInteger(0);
        return dispatcher.dispatch(world, byChunk.keySet(), chunksPerTick, pasteTimeBudgetMs, false, true, chunk -> {
            ChunkBucket bucket = byChunk.get(chunkKey(chunk.getX(), chunk.getZ()));
            applyChunkBiomes(world, bucket.biomes());
            var solids = bucket.solidVoxels();
            if (reflectiveOps.canWriteBlocks() && !solids.isEmpty()) {
                var accelerated = reflectiveOps.writeBlocks(chunk, solids.stream()
                        .map(v -> new BulkBlockPlan.BlockWrite(v.worldX(), v.worldY(), v.worldZ(), v.blockData()))
                        .toList());
                if (accelerated != null) {
                    return accelerated.thenRun(() -> totalPlaced.addAndGet(solids.size()));
                }
            }
            CompletableFuture<Void> placed = new CompletableFuture<>();
            placeVoxelSlices(world, chunk.getX(), chunk.getZ(), solids, 0, totalPlaced, placed);
            return placed;
        }).thenCompose(ignored -> {
            List<Long> phase2 = byChunk.entrySet().stream().filter(entry -> entry.getValue().hasPhase2Work())
                    .map(Map.Entry::getKey).toList();
            return dispatcher.dispatch(world, phase2, chunksPerTick, pasteTimeBudgetMs, false, true, chunk -> {
                ChunkBucket bucket = byChunk.get(chunkKey(chunk.getX(), chunk.getZ()));
                CompletableFuture<Void> attached = new CompletableFuture<>();
                placeVoxelSlices(world, chunk.getX(), chunk.getZ(), bucket.attachedVoxels(), 0, totalPlaced, attached);
                return attached.thenRun(() -> {
                    for (PlacedBlockEntity block : bucket.blockEntities()) {
                        applyBlockEntity(world, block, opts.signPlaceholders());
                    }
                    for (PlacedEntity entity : bucket.entities()) {
                        if (spawnParsedEntity(world, entity, opts.rotationDegrees())) {
                            totalEntities.incrementAndGet();
                        }
                    }
                });
            });
        }).thenApply(ignored -> new PasteResult(totalPlaced.get(), totalEntities.get(),
                (System.nanoTime() - startNano) / 1_000_000L, affectedChunks, plan.anchorOffset(), plan.blockCounts(),
                plan.pastedBounds()));
    }

    private static long chunkKey(int chunkX, int chunkZ) {
        return com.aether.runtime.spatial.BlockPos.packChunkKey(chunkX, chunkZ);
    }

    private record PastePlan(
            Map<Long, ChunkBucket> byChunk,
            int @Nullable [] anchorOffset,
            Map<String, Integer> blockCounts,
            @Nullable PasteResult.PasteBounds pastedBounds
    ) {
    }

    void placeVoxelSlices(
            World world,
            int cx,
            int cz,
            List<PlacedVoxel> voxels,
            int startIndex,
            AtomicInteger totalPlaced,
            CompletableFuture<Void> sliceDone
    ) {
        long budgetNanos = pasteTimeBudgetMs * 1_000_000L;
        long sliceStart = System.nanoTime();
        int idx = startIndex;
        int size = voxels.size();
        while (idx < size) {
            int end = Math.min(size, idx + 256);
            for (; idx < end; idx++) {
                PlacedVoxel v = voxels.get(idx);
                world.getBlockAt(v.worldX(), v.worldY(), v.worldZ()).setBlockData(v.blockData(), false);
                totalPlaced.incrementAndGet();
            }
            if (idx < size && scheduler != null && budgetNanos > 0 && System.nanoTime() - sliceStart >= budgetNanos) {
                final int nextIdx = idx;
                Location anchor = new Location(world, (cx << 4) + 8, world.getMinHeight() + 16, (cz << 4) + 8);
                scheduler.runAtLocationLater(
                        anchor,
                        () -> {
                            try {
                                placeVoxelSlices(world, cx, cz, voxels, nextIdx, totalPlaced, sliceDone);
                            } catch (Throwable error) {
                                sliceDone.completeExceptionally(error);
                            }
                        },
                        1L
                );
                return;
            }
        }
        sliceDone.complete(null);
    }

    static void applyChunkBiomes(World world, List<PlacedBiome> biomes) {
        int minY = world.getMinHeight();
        int maxY = world.getMaxHeight();
        for (PlacedBiome pb : biomes) {
            if (pb.worldY() == Integer.MIN_VALUE) {
                for (int y = minY; y < maxY; y += 4) {
                    world.setBiome(pb.worldX(), y, pb.worldZ(), pb.biome());
                }
            } else {
                world.setBiome(pb.worldX(), pb.worldY(), pb.worldZ(), pb.biome());
            }
        }
    }

    void applyBlockEntity(World world, PlacedBlockEntity be, Map<String, String> signPlaceholders) {
        try {
            Block block = world.getBlockAt(be.worldX(), be.worldY(), be.worldZ());
            BlockState state = block.getState();
            Map<String, Object> nbt = be.nbt();

            if (state instanceof InventoryHolder holder && nbt.get("Items") instanceof List<?> items) {
                Inventory inv = holder.getInventory();
                for (Object rawItem : items) {
                    if (!(rawItem instanceof Map<?, ?> itemMap)) {
                        continue;
                    }
                    ItemStack stack = SchematicBlockEntityCodec.deserializeItemMap(itemMap);
                    if (stack == null || stack.getType() == Material.AIR) {
                        continue;
                    }
                    int slot = asInt(itemMap.get("Slot"), -1);
                    if (slot >= 0 && slot < inv.getSize()) {
                        inv.setItem(slot, stack);
                    } else {
                        inv.addItem(stack);
                    }
                }
            } else if (state instanceof Sign sign) {
                applySignLines(sign, Side.FRONT, nbt.get("front_text"), nbt, signPlaceholders);
                applySignLines(sign, Side.BACK, nbt.get("back_text"), null, signPlaceholders);
                if (nbt.get("is_waxed") instanceof Number n && n.intValue() != 0) {
                    sign.setWaxed(true);
                }
                sign.update(true, false);
            } else if (state instanceof TrialSpawner trial) {
                if (nbt.get("is_ominous") instanceof Number n) {
                    trial.setOminous(n.intValue() != 0);
                }
                if (nbt.get("target_cooldown_length") instanceof Number n) {
                    trial.setCooldownLength(Math.max(1, n.intValue()));
                }
                if (nbt.get("required_player_range") instanceof Number n) {
                    trial.setRequiredPlayerRange(Math.max(1, n.intValue()));
                }
                if (nbt.get("normal_config") instanceof Map<?, ?> normalCfg) {
                    applyTrialSpawnerConfig(trial.getNormalConfiguration(), normalCfg);
                }
                if (nbt.get("ominous_config") instanceof Map<?, ?> ominousCfg) {
                    applyTrialSpawnerConfig(trial.getOminousConfiguration(), ominousCfg);
                }
                trial.update(true, false);
            } else if (state instanceof CreatureSpawner spawner) {
                String entityId = SchematicBlockEntityCodec.extractSpawnerEntityId(nbt);
                EntityType entityType = entityId != null ? matchEntityType(entityId) : null;
                if (entityType != null) {
                    spawner.setSpawnedType(entityType);
                }
                if (nbt.get("Delay") instanceof Number n) {
                    spawner.setDelay(n.intValue());
                }
                if (nbt.get("MinSpawnDelay") instanceof Number n) {
                    spawner.setMinSpawnDelay(Math.max(1, n.intValue()));
                }
                if (nbt.get("MaxSpawnDelay") instanceof Number n) {
                    spawner.setMaxSpawnDelay(Math.max(spawner.getMinSpawnDelay(), n.intValue()));
                }
                if (nbt.get("SpawnCount") instanceof Number n) {
                    spawner.setSpawnCount(Math.max(1, n.intValue()));
                }
                if (nbt.get("MaxNearbyEntities") instanceof Number n) {
                    spawner.setMaxNearbyEntities(Math.max(1, n.intValue()));
                }
                if (nbt.get("RequiredPlayerRange") instanceof Number n) {
                    spawner.setRequiredPlayerRange(Math.max(1, n.intValue()));
                }
                if (nbt.get("SpawnRange") instanceof Number n) {
                    spawner.setSpawnRange(Math.max(1, n.intValue()));
                }
                spawner.update(true, false);
            } else if (state instanceof Banner banner && nbt.get("patterns") instanceof List<?> rawPatterns) {
                List<Pattern> patterns = new ArrayList<>();
                for (Object rawPat : rawPatterns) {
                    if (!(rawPat instanceof Map<?, ?> pm)) {
                        continue;
                    }
                    String colorStr = pm.get("color") != null ? String.valueOf(pm.get("color")) : "WHITE";
                    String patStr = pm.get("pattern") != null ? String.valueOf(pm.get("pattern")) : "";
                    DyeColor color = parseDyeColor(colorStr);
                    PatternType type = matchPatternType(patStr);
                    if (color != null && type != null) {
                        patterns.add(new Pattern(color, type));
                    }
                }
                if (!patterns.isEmpty()) {
                    banner.setPatterns(patterns);
                    banner.update(true, false);
                }
            } else if (state instanceof Skull skull) {
                applySkullProfile(skull, nbt);
            }
        } catch (Throwable ex) {
            plugin.getComponentLogger().warn("Failed to apply schematic block entity '{}' at {},{},{}: {}",
                    be.id(), be.worldX(), be.worldY(), be.worldZ(), ex.getMessage());
        }
    }

    void applyTrialSpawnerConfig(TrialSpawnerConfiguration cfg, Map<?, ?> map) {
        if (map.get("ticks_between_spawn") instanceof Number n) {
            cfg.setDelay(n.intValue());
        }
        if (map.get("spawn_range") instanceof Number n) {
            cfg.setSpawnRange(Math.max(1, n.intValue()));
        }
        if (map.get("total_mobs") instanceof Number n) {
            cfg.setBaseSpawnsBeforeCooldown(n.floatValue());
        }
        if (map.get("simultaneous_mobs") instanceof Number n) {
            cfg.setBaseSimultaneousEntities(n.floatValue());
        }
        if (map.get("total_mobs_added_per_player") instanceof Number n) {
            cfg.setAdditionalSpawnsBeforeCooldown(n.floatValue());
        }
        if (map.get("simultaneous_mobs_added_per_player") instanceof Number n) {
            cfg.setAdditionalSimultaneousEntities(n.floatValue());
        }
        if (map.get("loot_tables_to_eject") instanceof List<?> rawRewards) {
            Map<LootTable, Integer> rewards = new LinkedHashMap<>();
            for (Object item : rawRewards) {
                if (!(item instanceof Map<?, ?> rm) || rm.get("data") == null) {
                    continue;
                }
                NamespacedKey key = NamespacedKey.fromString(String.valueOf(rm.get("data")).trim().toLowerCase(Locale.ROOT));
                LootTable lt = key != null ? Bukkit.getLootTable(key) : null;
                if (lt != null) {
                    rewards.put(lt, Math.max(1, asInt(rm.get("weight"), 1)));
                }
            }
            if (!rewards.isEmpty()) {
                cfg.setPossibleRewards(rewards);
            }
        }
        if (map.get("spawn_potentials") instanceof List<?> rawPotentials && !rawPotentials.isEmpty()) {
            List<SpawnerEntry> entries = new ArrayList<>();
            for (Object item : rawPotentials) {
                if (!(item instanceof Map<?, ?> pm)) {
                    continue;
                }
                int weight = Math.max(1, asInt(pm.get("weight"), 1));
                EntitySnapshot snapshot = null;
                if (pm.get("snapshot") instanceof String snapStr && !snapStr.isBlank()) {
                    try {
                        snapshot = Bukkit.getEntityFactory().createEntitySnapshot(snapStr);
                    } catch (Throwable ignored) {
                    }
                } else if (pm.get("data") instanceof Map<?, ?> dataMap
                        && dataMap.get("entity") instanceof Map<?, ?> entMap
                        && entMap.get("id") != null) {
                    try {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> casted = (Map<String, Object>) entMap;
                        snapshot = Bukkit.getEntityFactory().createEntitySnapshot(
                                SnbtCodec.toEntitySnbt(String.valueOf(entMap.get("id")), casted));
                    } catch (Throwable ignored) {
                    }
                }
                if (snapshot != null) {
                    SpawnRule rule = null;
                    if (pm.get("spawn_rule") instanceof Map<?, ?> ruleMap) {
                        try {
                            @SuppressWarnings("unchecked")
                            Map<String, Object> castedRule = (Map<String, Object>) ruleMap;
                            rule = SpawnRule.deserialize(castedRule);
                        } catch (Throwable ignored) {
                        }
                    }
                    entries.add(new SpawnerEntry(snapshot, weight, rule));
                }
            }
            if (!entries.isEmpty()) {
                cfg.setPotentialSpawns(entries);
            }
        } else if (map.get("spawned_type") instanceof String typeKey) {
            EntityType type = matchEntityType(typeKey);
            if (type != null) {
                cfg.setSpawnedType(type);
            }
        }
    }

    static void applySkullProfile(Skull skull, Map<String, Object> nbt) {
        SchematicBlockEntityCodec.applySkullProfile(skull, nbt);
    }

    static void applySignLines(
            Sign sign,
            Side side,
            @Nullable Object sideObj,
            @Nullable Map<String, Object> legacyRoot,
            Map<String, String> placeholders
    ) {
        SchematicBlockEntityCodec.applySignLines(sign, side, sideObj, legacyRoot, placeholders);
    }

    static String extractPlainSignText(String raw) {
        return SchematicBlockEntityCodec.extractPlainSignText(raw);
    }

    private boolean spawnParsedEntity(World world, PlacedEntity ent, int rotationDegrees) {
        return regionOps.spawnParsedEntity(world, ent, rotationDegrees);
    }

    static @Nullable EntityType matchEntityType(String rawId) {
        if (rawId == null || rawId.isBlank()) {
            return null;
        }
        NamespacedKey key = NamespacedKey.fromString(rawId.trim().toLowerCase(Locale.ROOT));
        if (key == null) {
            return null;
        }
        return Registry.ENTITY_TYPE.get(key);
    }

    @SuppressWarnings("UnstableApiUsage")
    static @Nullable Biome matchBiome(String rawId) {
        if (rawId == null || rawId.isBlank() || Bukkit.getServer() == null) {
            return null;
        }
        NamespacedKey key = NamespacedKey.fromString(rawId.trim().toLowerCase(Locale.ROOT));
        if (key == null) {
            return null;
        }
        return RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME).get(key);
    }

    @SuppressWarnings("UnstableApiUsage")
    static @Nullable PatternType matchPatternType(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        NamespacedKey key = NamespacedKey.fromString(raw.trim().toLowerCase(Locale.ROOT));
        if (key != null) {
            return RegistryAccess.registryAccess().getRegistry(RegistryKey.BANNER_PATTERN).get(key);
        }
        return null;
    }

    @SuppressWarnings("UnstableApiUsage")
    static <T extends org.bukkit.Keyed> @Nullable T matchRegistry(RegistryKey<T> registryKey, String raw) {
        NamespacedKey key = NamespacedKey.fromString(raw.trim().toLowerCase(Locale.ROOT));
        if (key == null) {
            return null;
        }
        return RegistryAccess.registryAccess().getRegistry(registryKey).get(key);
    }

    static float asFloat(@Nullable Object obj, float fallback) {
        return obj instanceof Number n ? n.floatValue() : fallback;
    }

    public CompletableFuture<Void> clearRegion(World world, int minBlockX, int maxBlockX, int minBlockZ, int maxBlockZ, ChunkWipeOptions options) {
        return regionOps.clearRegion(world, minBlockX, maxBlockX, minBlockZ, maxBlockZ, options);
    }

    public CompletableFuture<Void> captureRegion(World world, int minBlockX, int minBlockY, int minBlockZ, int maxBlockX, int maxBlockY, int maxBlockZ, Path outputFile) {
        return regionOps.captureRegion(world, minBlockX, minBlockY, minBlockZ, maxBlockX, maxBlockY, maxBlockZ, outputFile);
    }

    public CompletableFuture<Void> captureRegion(World world, int minBlockX, int minBlockY, int minBlockZ, int maxBlockX, int maxBlockY, int maxBlockZ, Path outputFile, SchematicCaptureOptions options) {
        return regionOps.captureRegion(world, minBlockX, minBlockY, minBlockZ, maxBlockX, maxBlockY, maxBlockZ, outputFile, options);
    }

    public CompletableFuture<List<PreviewBlock>> readPreviewBlocks(Path schematicFile, int maxBlocks) {
        return regionOps.readPreviewBlocks(schematicFile, maxBlocks);
    }

    public CompletableFuture<Map<String, Integer>> analyzeBlockCounts(Path schematicFile) {
        return regionOps.analyzeBlockCounts(schematicFile);
    }

    public void invalidateCache() {
        cache.invalidateAll();
    }

    CachedSchematic loadCachedSchematic(Path file) {
        Path norm = file.toAbsolutePath().normalize();
        try {
            FileTime mtime = Files.getLastModifiedTime(norm);
            CachedSchematic cached = cache.getIfPresent(norm);
            if (cached != null && cached.lastModified().equals(mtime)) {
                return cached;
            }
            SpongeSchematicCodec.ParsedSchematic parsed = SpongeSchematicCodec.read(norm);
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (SpongeSchematicCodec.Voxel v : parsed.nonAirVoxels()) {
                String state = v.blockDataString();
                int bracket = state.indexOf('[');
                String blockId = bracket > 0 ? state.substring(0, bracket) : state;
                counts.merge(blockId, 1, Integer::sum);
            }
            CachedSchematic built = new CachedSchematic(mtime, parsed, Collections.unmodifiableMap(counts));
            cache.put(norm, built);
            return built;
        } catch (IOException ex) {
            throw new RuntimeException("Failed to read schematic " + norm, ex);
        }
    }

    static StructureRotation toStructureRotation(int degrees) {
        int normalized = ((degrees % 360) + 360) % 360;
        return switch (normalized) {
            case 90 -> StructureRotation.CLOCKWISE_90;
            case 180 -> StructureRotation.CLOCKWISE_180;
            case 270 -> StructureRotation.COUNTERCLOCKWISE_90;
            default -> StructureRotation.NONE;
        };
    }

    static int[] rotate(int dx, int dz, int degrees) {
        int normalized = ((degrees % 360) + 360) % 360;
        return switch (normalized) {
            case 90 -> new int[]{-dz, dx};
            case 180 -> new int[]{-dx, -dz};
            case 270 -> new int[]{dz, -dx};
            default -> new int[]{dx, dz};
        };
    }

    static double[] rotateDouble(double dx, double dz, int degrees) {
        int normalized = ((degrees % 360) + 360) % 360;
        return switch (normalized) {
            case 90 -> new double[]{-dz, dx};
            case 180 -> new double[]{-dx, -dz};
            case 270 -> new double[]{dz, -dx};
            default -> new double[]{dx, dz};
        };
    }
}
