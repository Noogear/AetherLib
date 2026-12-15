package com.aether.world.backend;

import com.aether.runtime.PaperRuntime;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.world.WorldEngineDiagnostics;
import com.aether.world.api.BiomeFillOptions;
import com.aether.world.api.ChunkWipeOptions;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.PalettedContainerRO;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.craftbukkit.CraftChunk;
import org.bukkit.craftbukkit.CraftWorld;
import org.bukkit.craftbukkit.block.CraftBiome;
import org.bukkit.craftbukkit.block.data.CraftBlockData;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.ToIntFunction;
import java.util.stream.Stream;

/**
 * Direct un-obfuscated Paper/Folia 26.3 chunk backend compiled against {@code paperDevBundle}.
 * Every capability degrades independently to the Paper-API fallback if a fork modifies an internal signature.
 */
public final class PaperDirectWorldOps {

    public interface BlockWriteBatch {
        int size();
        int x(int index);
        int y(int index);
        int z(int index);
        BlockData data(int index);
    }

    private static final @Nullable VarHandle SECTION_BIOMES = findVarHandle(LevelChunkSection.class, "biomes", PalettedContainer.class);
    private static final @Nullable VarHandle PALETTE_STRATEGY = findVarHandle(PalettedContainer.class, "strategy", Strategy.class);
    private static final boolean DIRECT_AVAILABLE = checkDirectClasses();

    private final @Nullable AetherScheduler scheduler;
    private final Map<String, String> capabilities = new ConcurrentHashMap<>();
    private final Map<ThreadedLevelLightEngine, Map<ChunkPos, List<CompletableFuture<Void>>>> relightBatches = new LinkedHashMap<>();

    public PaperDirectWorldOps(boolean enabled, @Nullable AetherScheduler scheduler) {
        this.scheduler = scheduler;
        String init = (enabled && DIRECT_AVAILABLE) ? "ACTIVE" : "API fallback";
        capabilities.put("CORE_CHUNK", init);
        capabilities.put("FAST_BIOME", init);
        capabilities.put("FAST_WIPE", (enabled && DIRECT_AVAILABLE && PALETTE_STRATEGY != null) ? "ACTIVE" : "API fallback");
        capabilities.put("FAST_BULK_SET", init);
        capabilities.put("FAST_CAPTURE", init);
        capabilities.put("FAST_BIOME_REFRESH", init);
    }

    private static boolean checkDirectClasses() {
        try {
            Class.forName("org.bukkit.craftbukkit.CraftChunk", false, PaperDirectWorldOps.class.getClassLoader());
            return org.bukkit.Bukkit.getServer() != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static @Nullable VarHandle findVarHandle(Class<?> owner, String field, Class<?> type) {
        try {
            return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).findVarHandle(owner, field, type);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public boolean active(String capability) {
        return "ACTIVE".equals(capabilities.get(capability));
    }

    private void disable(String capability, Throwable error) {
        capabilities.put(capability, "API fallback (" + error.getClass().getSimpleName() + ": " + error.getMessage() + ")");
    }

    public WorldEngineDiagnostics diagnostics() {
        boolean fast = capabilities.entrySet().stream()
                .anyMatch(e -> !"CORE_CHUNK".equals(e.getKey()) && "ACTIVE".equals(e.getValue()));
        return new WorldEngineDiagnostics(fast ? "paper-direct" : "paper-api", new LinkedHashMap<>(capabilities));
    }

    public boolean canWriteBlocks() {
        return active("FAST_BULK_SET");
    }

    @SuppressWarnings({"unchecked", "deprecation"})
    public boolean fillBiomes(Chunk chunk, BiomeFillOptions options) {
        if (!active("FAST_BIOME") || !(chunk instanceof CraftChunk craftChunk)) {
            return false;
        }
        try {
            LevelChunk nativeChunk = (LevelChunk) craftChunk.getHandle(ChunkStatus.FULL);
            LevelChunkSection[] sections = nativeChunk.getSections();
            Holder<Biome> holder = CraftBiome.bukkitToMinecraftHolder(options.biome());
            int baseX = chunk.getX() << 4;
            int baseZ = chunk.getZ() << 4;
            World world = chunk.getWorld();
            int baseY = world.getMinHeight();
            int x0 = Math.max(options.minX(), baseX) >> 2;
            int z0 = Math.max(options.minZ(), baseZ) >> 2;
            int x1 = Math.min(options.maxX(), baseX + 15) >> 2;
            int z1 = Math.min(options.maxZ(), baseZ + 15) >> 2;
            int y0 = Math.max(options.minY(), baseY) >> 2;
            int y1 = Math.min(options.maxY(), world.getMaxHeight() - 1) >> 2;
            for (int sectionIndex = 0; sectionIndex < sections.length; sectionIndex++) {
                int lowY = (baseY >> 2) + sectionIndex * 4;
                int from = Math.max(y0, lowY);
                int to = Math.min(y1, lowY + 3);
                if (from > to) continue;
                LevelChunkSection section = sections[sectionIndex];
                PalettedContainer<Holder<Biome>> palette = (PalettedContainer<Holder<Biome>>) section.getBiomes();
                if (SECTION_BIOMES != null && PALETTE_STRATEGY != null
                        && x1 - x0 == 3 && z1 - z0 == 3 && to - from == 3) {
                    Strategy<Holder<Biome>> strategy = (Strategy<Holder<Biome>>) PALETTE_STRATEGY.get(palette);
                    SECTION_BIOMES.set(section, new PalettedContainer<>(holder, strategy));
                } else {
                    for (int y = from; y <= to; y++) {
                        for (int z = z0; z <= z1; z++) {
                            for (int x = x0; x <= x1; x++) {
                                palette.set(x & 3, y & 3, z & 3, holder);
                            }
                        }
                    }
                }
            }
            nativeChunk.markUnsaved();
            return true;
        } catch (Throwable error) {
            disable("FAST_BIOME", error);
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    public void resendBiomes(World world, Chunk chunk) {
        if (chunk == null) return;
        resendBiomesForChunks(world, List.of(chunk));
    }

    /**
     * Batch-resends biome data for all given chunks in one native chunk-map call when available.
     */
    @SuppressWarnings("deprecation")
    public void resendBiomesForChunks(World world, List<Chunk> chunks) {
        if (world == null || chunks == null || chunks.isEmpty()) return;
        if (active("FAST_BIOME_REFRESH") && world instanceof CraftWorld cw) {
            try {
                ServerLevel level = cw.getHandle();
                List<ChunkAccess> natives = new ArrayList<>(chunks.size());
                for (Chunk chunk : chunks) {
                    if (chunk instanceof CraftChunk cc && chunk.getWorld() == world
                            && !chunk.getPlayersSeeingChunk().isEmpty()) {
                        natives.add((LevelChunk) cc.getHandle(ChunkStatus.FULL));
                    }
                }
                if (!natives.isEmpty()) {
                    level.getChunkSource().chunkMap.resendBiomesForChunks(natives);
                }
                return;
            } catch (Throwable error) {
                disable("FAST_BIOME_REFRESH", error);
            }
        }
        for (Chunk chunk : chunks) {
            if (chunk != null && chunk.getWorld() == world && !chunk.getPlayersSeeingChunk().isEmpty()) {
                world.refreshChunk(chunk.getX(), chunk.getZ());
            }
        }
    }

    @SuppressWarnings({"unchecked", "deprecation"})
    public @Nullable CompletableFuture<Void> wipeChunk(Chunk chunk, ChunkWipeOptions options) {
        if (!active("FAST_WIPE") || PALETTE_STRATEGY == null
                || !(chunk instanceof CraftChunk craftChunk)
                || !(chunk.getWorld() instanceof CraftWorld craftWorld)) {
            return null;
        }
        boolean replaced = false;
        try {
            LevelChunk handle = (LevelChunk) craftChunk.getHandle(ChunkStatus.FULL);
            ServerLevel level = craftWorld.getHandle();
            LevelChunkSection[] sections = handle.getSections();
            BlockState air = Blocks.AIR.defaultBlockState();
            LevelChunkSection[] empty = new LevelChunkSection[sections.length];
            for (int i = 0; i < sections.length; i++) {
                Strategy<BlockState> strategy = (Strategy<BlockState>) PALETTE_STRATEGY.get(sections[i].getStates());
                PalettedContainer<BlockState> airStates = new PalettedContainer<>(air, strategy);
                PalettedContainer<Holder<Biome>> biomes = (PalettedContainer<Holder<Biome>>) sections[i].getBiomes();
                empty[i] = new LevelChunkSection(airStates, biomes);
            }
            ThreadedLevelLightEngine light = (ThreadedLevelLightEngine) level.getChunkSource().getLightEngine();
            ChunkPos chunkPos = handle.getPos();
            Set<Heightmap.Types> hmTypes = snapshotHeightmapTypes(handle);
            PoiManager poiManager = level.getPoiManager();
            int x = chunk.getX() << 4;
            int z = chunk.getZ() << 4;
            BoundingBox area = new BoundingBox(x, chunk.getWorld().getMinHeight(), z,
                    x + 15, chunk.getWorld().getMaxHeight() - 1, z + 15);
            level.getBlockTicks().clearArea(area);
            level.getFluidTicks().clearArea(area);
            try (Stream<PoiRecord> records = poiManager.getInChunk(ignored -> true, chunkPos, PoiManager.Occupancy.ANY)) {
                for (PoiRecord record : records.toList()) {
                    poiManager.remove(record.getPos());
                }
            }
            for (BlockPos pos : List.copyOf(handle.getBlockEntitiesPos())) {
                handle.removeBlockEntity(pos);
            }
            Arrays.fill(handle.getPostProcessing(), null);
            System.arraycopy(empty, 0, sections, 0, empty.length);
            replaced = true;
            if (options.resetBiome() != null) {
                var fill = new BiomeFillOptions(x, chunk.getWorld().getMinHeight(), z, x + 15,
                        chunk.getWorld().getMaxHeight() - 1, z + 15, options.resetBiome(), false, false, false);
                if (!fillBiomes(chunk, fill)) {
                    PurePaperApiWorldOps.fillBiomes(chunk, fill);
                }
            }
            return finishUpdate(handle, light, chunkPos, hmTypes).whenComplete((ignored, error) -> {
                if (error != null) disable("FAST_WIPE", error);
            });
        } catch (Throwable error) {
            disable("FAST_WIPE", error);
            return replaced ? CompletableFuture.failedFuture(error) : null;
        }
    }

    /**
     * Writes arbitrary solid/air blocks directly into {@link LevelChunkSection} with full
     * BlockEntity removal/creation, POI synchronization, overwritten tick cleanup, heightmap
     * re-priming, batched Starlight relight, and client chunk refresh.
     */
    public @Nullable CompletableFuture<Void> writeBlocks(Chunk chunk, BlockWriteBatch batch) {
        int count = batch.size();
        if (!active("FAST_BULK_SET") || count == 0
                || !(chunk instanceof CraftChunk craftChunk)
                || !(chunk.getWorld() instanceof CraftWorld craftWorld)) {
            return null;
        }
        World world = chunk.getWorld();
        int minY = world.getMinHeight();
        int maxY = world.getMaxHeight();
        int cx = chunk.getX();
        int cz = chunk.getZ();
        boolean written = false;
        try {
            LevelChunk handle = (LevelChunk) craftChunk.getHandle(ChunkStatus.FULL);
            ServerLevel level = craftWorld.getHandle();
            LevelChunkSection[] sections = handle.getSections();
            ThreadedLevelLightEngine light = (ThreadedLevelLightEngine) level.getChunkSource().getLightEngine();
            ChunkPos chunkPos = handle.getPos();
            Set<Heightmap.Types> hmTypes = snapshotHeightmapTypes(handle);
            PoiManager poiManager = level.getPoiManager();
            BlockPos.MutableBlockPos mutPos = new BlockPos.MutableBlockPos();
            boolean hasBlockTicks = level.getBlockTicks().count() > 0;
            boolean hasFluidTicks = level.getFluidTicks().count() > 0;
            boolean anyChanged = false;
            int clearBlockMinX = Integer.MAX_VALUE, clearBlockMinY = Integer.MAX_VALUE, clearBlockMinZ = Integer.MAX_VALUE;
            int clearBlockMaxX = Integer.MIN_VALUE, clearBlockMaxY = Integer.MIN_VALUE, clearBlockMaxZ = Integer.MIN_VALUE;
            int clearFluidMinX = Integer.MAX_VALUE, clearFluidMinY = Integer.MAX_VALUE, clearFluidMinZ = Integer.MAX_VALUE;
            int clearFluidMaxX = Integer.MIN_VALUE, clearFluidMaxY = Integer.MIN_VALUE, clearFluidMaxZ = Integer.MIN_VALUE;

            for (int i = 0; i < count; i++) {
                int wx = batch.x(i);
                int wy = batch.y(i);
                int wz = batch.z(i);
                if ((wx >> 4) != cx || (wz >> 4) != cz || wy < minY || wy >= maxY) {
                    continue;
                }
                BlockData bd = batch.data(i);
                if (!(bd instanceof CraftBlockData craftData)) {
                    return written ? CompletableFuture.failedFuture(new IllegalStateException("Non-CraftBlockData in batch")) : null;
                }
                BlockState newState = craftData.getState();
                LevelChunkSection section = sections[(wy - minY) >> 4];
                BlockState oldState = section.setBlockState(wx & 15, wy & 15, wz & 15, newState, false);
                if (oldState == newState) {
                    continue;
                }
                written = true;
                anyChanged = true;

                BlockPos immutablePos = null;
                if (oldState.hasBlockEntity()) {
                    handle.removeBlockEntity(mutPos.set(wx, wy, wz));
                }
                if (newState.hasBlockEntity() && newState.getBlock() instanceof EntityBlock entityBlock) {
                    immutablePos = new BlockPos(wx, wy, wz);
                    BlockEntity be = entityBlock.newBlockEntity(immutablePos, newState);
                    if (be != null) {
                        handle.addAndRegisterBlockEntity(be);
                    }
                }
                Optional<Holder<PoiType>> oldPoi = PoiTypes.forState(oldState);
                Optional<Holder<PoiType>> newPoi = PoiTypes.forState(newState);
                if (!Objects.equals(oldPoi, newPoi)) {
                    if (immutablePos == null) immutablePos = new BlockPos(wx, wy, wz);
                    if (oldPoi.isPresent()) {
                        poiManager.remove(immutablePos);
                    }
                    if (newPoi.isPresent()) {
                        poiManager.add(immutablePos, newPoi.get());
                    }
                }
                if (!oldState.isAir()) {
                    if (hasBlockTicks) {
                        clearBlockMinX = Math.min(clearBlockMinX, wx);
                        clearBlockMinY = Math.min(clearBlockMinY, wy);
                        clearBlockMinZ = Math.min(clearBlockMinZ, wz);
                        clearBlockMaxX = Math.max(clearBlockMaxX, wx);
                        clearBlockMaxY = Math.max(clearBlockMaxY, wy);
                        clearBlockMaxZ = Math.max(clearBlockMaxZ, wz);
                    }
                    if (!oldState.getFluidState().isEmpty() && hasFluidTicks) {
                        clearFluidMinX = Math.min(clearFluidMinX, wx);
                        clearFluidMinY = Math.min(clearFluidMinY, wy);
                        clearFluidMinZ = Math.min(clearFluidMinZ, wz);
                        clearFluidMaxX = Math.max(clearFluidMaxX, wx);
                        clearFluidMaxY = Math.max(clearFluidMaxY, wy);
                        clearFluidMaxZ = Math.max(clearFluidMaxZ, wz);
                    }
                }
            }
            if (!anyChanged) {
                return CompletableFuture.completedFuture(null);
            }
            if (clearBlockMinX <= clearBlockMaxX) {
                level.getBlockTicks().clearArea(new BoundingBox(clearBlockMinX, clearBlockMinY, clearBlockMinZ,
                        clearBlockMaxX, clearBlockMaxY, clearBlockMaxZ));
            }
            if (clearFluidMinX <= clearFluidMaxX) {
                level.getFluidTicks().clearArea(new BoundingBox(clearFluidMinX, clearFluidMinY, clearFluidMinZ,
                        clearFluidMaxX, clearFluidMaxY, clearFluidMaxZ));
            }
            return finishUpdate(handle, light, chunkPos, hmTypes)
                    .thenCompose(ignored -> refreshWrittenChunk(chunk))
                    .whenComplete((ignored, error) -> {
                        if (error != null) disable("FAST_BULK_SET", error);
                    });
        } catch (Throwable error) {
            disable("FAST_BULK_SET", error);
            return written ? CompletableFuture.failedFuture(error) : null;
        }
    }

    /**
     * Captures block state IDs and optional 4x4x4-sampled biome IDs directly from {@link LevelChunkSection},
     * skipping empty sections and serializing each distinct {@link BlockState} only once.
     */
    public boolean captureChunk(
            Chunk chunk,
            int minBlockX, int minBlockY, int minBlockZ,
            int bx0, int bx1, int bz0, int bz1, int maxBlockY,
            int width, int length,
            boolean saveAir,
            int[] capturedStateIds,
            int @Nullable [] capturedBiomeIds,
            ToIntFunction<String> stateIdResolver,
            @Nullable ToIntFunction<String> biomeIdResolver
    ) {
        if (!active("FAST_CAPTURE") || !(chunk instanceof CraftChunk craftChunk)) {
            return false;
        }
        try {
            LevelChunk handle = (LevelChunk) craftChunk.getHandle(ChunkStatus.FULL);
            LevelChunkSection[] sections = handle.getSections();
            int worldMinY = chunk.getWorld().getMinHeight();
            int layerArea = width * length;
            IdentityHashMap<BlockState, Integer> localStateIds = new IdentityHashMap<>(64);
            IdentityHashMap<Holder<Biome>, Integer> localBiomeIds = capturedBiomeIds != null ? new IdentityHashMap<>(8) : null;

            int minSec = Math.max(0, (minBlockY - worldMinY) >> 4);
            int maxSec = Math.min(sections.length - 1, (maxBlockY - worldMinY) >> 4);
            for (int secIdx = minSec; secIdx <= maxSec; secIdx++) {
                LevelChunkSection section = sections[secIdx];
                int secMinY = worldMinY + (secIdx << 4);
                int y0 = Math.max(minBlockY, secMinY);
                int y1 = Math.min(maxBlockY, secMinY + 15);

                if (!section.hasOnlyAir()) {
                    PalettedContainer<BlockState> states = section.getStates();
                    for (int y = y0; y <= y1; y++) {
                        int ly = y & 15;
                        int yBase = (y - minBlockY) * layerArea;
                        for (int z = bz0; z <= bz1; z++) {
                            int lz = z & 15;
                            int zBase = yBase + (z - minBlockZ) * width - minBlockX;
                            for (int x = bx0; x <= bx1; x++) {
                                BlockState st = states.get(x & 15, ly, lz);
                                if (!saveAir && st.isAir()) {
                                    continue; // 0 == minecraft:air
                                }
                                Integer cached = localStateIds.get(st);
                                int sid;
                                if (cached != null) {
                                    sid = cached;
                                } else {
                                    String str = CraftBlockData.createData(st).getAsString(false);
                                    sid = stateIdResolver.applyAsInt(str);
                                    localStateIds.put(st, sid);
                                }
                                capturedStateIds[zBase + x] = sid;
                            }
                        }
                    }
                }

                if (capturedBiomeIds != null && biomeIdResolver != null && localBiomeIds != null) {
                    PalettedContainerRO<Holder<Biome>> biomes = section.getBiomes();
                    int[] cellIds = new int[64];
                    int cy0 = (y0 & 15) >> 2, cy1 = (y1 & 15) >> 2;
                    int cz0 = (bz0 & 15) >> 2, cz1 = (bz1 & 15) >> 2;
                    int cx0 = (bx0 & 15) >> 2, cx1 = (bx1 & 15) >> 2;
                    for (int cy = cy0; cy <= cy1; cy++) {
                        for (int cz = cz0; cz <= cz1; cz++) {
                            for (int cxCell = cx0; cxCell <= cx1; cxCell++) {
                                Holder<Biome> bh = biomes.get(cxCell, cy, cz);
                                Integer cached = localBiomeIds.get(bh);
                                int bid;
                                if (cached != null) {
                                    bid = cached;
                                } else {
                                    String key = bh.unwrapKey().map(k -> k.identifier().toString()).orElse("minecraft:plains");
                                    bid = biomeIdResolver.applyAsInt(key);
                                    localBiomeIds.put(bh, bid);
                                }
                                cellIds[(cy << 4) | (cz << 2) | cxCell] = bid;
                            }
                        }
                    }
                    for (int y = y0; y <= y1; y++) {
                        int cyShift = ((y & 15) >> 2) << 4;
                        int yBase = (y - minBlockY) * layerArea;
                        for (int z = bz0; z <= bz1; z++) {
                            int czShift = cyShift | (((z & 15) >> 2) << 2);
                            int zBase = yBase + (z - minBlockZ) * width - minBlockX;
                            for (int x = bx0; x <= bx1; x++) {
                                capturedBiomeIds[zBase + x] = cellIds[czShift | ((x & 15) >> 2)];
                            }
                        }
                    }
                }
            }
            return true;
        } catch (Throwable error) {
            disable("FAST_CAPTURE", error);
            return false;
        }
    }

    private static Set<Heightmap.Types> snapshotHeightmapTypes(LevelChunk handle) {
        return handle.heightmaps.isEmpty() ? EnumSet.noneOf(Heightmap.Types.class) : EnumSet.copyOf(handle.heightmaps.keySet());
    }

    private CompletableFuture<Void> finishUpdate(LevelChunk handle, ThreadedLevelLightEngine engine,
                                                 ChunkPos pos, Set<Heightmap.Types> hmTypes) {
        handle.markUnsaved();
        handle.heightmaps.clear();
        if (!hmTypes.isEmpty()) {
            Heightmap.primeHeightmaps(handle, hmTypes);
        }
        CompletableFuture<Void> completed = new CompletableFuture<>();
        if (scheduler == null || PaperRuntime.isFolia()) {
            relight(engine, Map.of(pos, List.of(completed)));
        } else {
            synchronized (relightBatches) {
                var batch = relightBatches.get(engine);
                if (batch == null) {
                    batch = new LinkedHashMap<>();
                    relightBatches.put(engine, batch);
                    try {
                        scheduler.runGlobalLater(() -> {
                            Map<ChunkPos, List<CompletableFuture<Void>>> work;
                            synchronized (relightBatches) {
                                work = relightBatches.remove(engine);
                            }
                            if (work != null) relight(engine, work);
                        }, 1L);
                    } catch (RuntimeException error) {
                        relightBatches.remove(engine);
                        completed.completeExceptionally(error);
                    }
                }
                batch.computeIfAbsent(pos, ignored -> new ArrayList<>()).add(completed);
            }
        }
        return completed.orTimeout(45, TimeUnit.SECONDS);
    }

    private static void relight(ThreadedLevelLightEngine engine, Map<ChunkPos, List<CompletableFuture<Void>>> batch) {
        try {
            Set<ChunkPos> visited = ConcurrentHashMap.newKeySet();
            Consumer<ChunkPos> visit = visited::add;
            IntConsumer done = count -> batch.forEach((position, futures) -> {
                if (visited.contains(position)) {
                    futures.forEach(f -> f.complete(null));
                } else {
                    var ex = new IllegalStateException("Lighting engine skipped modified chunk");
                    futures.forEach(f -> f.completeExceptionally(ex));
                }
            });
            engine.starlight$serverRelightChunks(batch.keySet(), visit, done);
        } catch (Throwable error) {
            batch.values().forEach(futures -> futures.forEach(f -> f.completeExceptionally(error)));
        }
    }

    @SuppressWarnings("deprecation")
    private CompletableFuture<Void> refreshWrittenChunk(Chunk chunk) {
        World world = chunk.getWorld();
        CompletableFuture<Void> result = new CompletableFuture<>();
        Runnable refresh = () -> {
            try {
                if (!chunk.getPlayersSeeingChunk().isEmpty()) {
                    world.refreshChunk(chunk.getX(), chunk.getZ());
                }
                result.complete(null);
            } catch (Throwable error) {
                result.completeExceptionally(error);
            }
        };
        if (scheduler == null) {
            refresh.run();
        } else {
            scheduler.runHereOrAtChunk(world, chunk.getX(), chunk.getZ(), refresh);
        }
        return result;
    }
}
