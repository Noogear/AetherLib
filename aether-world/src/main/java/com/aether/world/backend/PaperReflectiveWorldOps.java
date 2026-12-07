package com.aether.world.backend;

import com.aether.runtime.PaperRuntime;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.world.api.BiomeFillOptions;
import com.aether.world.api.BulkBlockPlan;
import com.aether.world.api.ChunkWipeOptions;
import com.aether.world.api.WorldOpsBackend;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.World;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Predicate;
import java.util.stream.Stream;

public final class PaperReflectiveWorldOps implements WorldOpsBackend {
    private final PaperReflectiveBridge bridge;

    private final @Nullable AetherScheduler scheduler;
    private final Map<Object, Map<Object, List<CompletableFuture<Void>>>> relightBatches = new LinkedHashMap<>();

    public PaperReflectiveWorldOps(PaperReflectiveBridge bridge, @Nullable AetherScheduler scheduler) {
        this.bridge = bridge;
        this.scheduler = scheduler;
    }

    @Override
    public boolean fillBiomes(Chunk chunk, BiomeFillOptions options) {
        var biome = bridge.biomes;
        if (biome == null || !bridge.active("FAST_BIOME")) {
            return false;
        }
        try {
            Object nativeChunk = bridge.core.handle(chunk);
            Object[] sections = (Object[]) bridge.core.sections().invoke(nativeChunk);
            Object holder = biome.holder().invoke(options.biome());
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
                if (from > to) {
                    continue;
                }
                Object section = sections[sectionIndex];
                Object palette = biome.palettes().invoke(section);
                if (biome.paletteField() != null && x1 - x0 == 3 && z1 - z0 == 3 && to - from == 3) {
                    Object replacement = single(biome.singleValue(), biome.strategy(), palette, holder);
                    biome.paletteField().invoke(section, replacement);
                } else {
                    for (int y = from; y <= to; y++) {
                        for (int z = z0; z <= z1; z++) {
                            for (int x = x0; x <= x1; x++) {
                                biome.set().invoke(palette, x & 3, y & 3, z & 3, holder);
                            }
                        }
                    }
                }
            }
            bridge.core.markUnsaved().invoke(nativeChunk);
            return true;
        } catch (Throwable error) {
            bridge.disable("FAST_BIOME", error);
            return false;
        }
    }

    @Override
    public @Nullable Map<Material, Long> countBlocks(Chunk chunk) {
        var operation = bridge.counts;
        if (operation == null || !bridge.active("FAST_COUNT")) {
            return null;
        }
        try {
            Object[] sections = (Object[]) bridge.core.sections().invoke(bridge.core.handle(chunk));
            Map<Material, Long> counts = new EnumMap<>(Material.class);
            Object callback = Proxy.newProxyInstance(operation.consumer().getClassLoader(),
                    new Class<?>[]{operation.consumer()}, (self, method, args) -> {
                        Object block = operation.block().invoke(args[0]);
                        Material material = (Material) operation.material().invoke(block);
                        counts.merge(material, ((Number) args[1]).longValue(), Long::sum);
                        return null;
                    });
            for (Object section : sections) {
                operation.count().invoke(operation.states().invoke(section), callback);
            }
            return counts;
        } catch (Throwable error) {
            bridge.disable("FAST_COUNT", error);
            return null;
        }
    }

    public @Nullable CompletableFuture<Void> wipeChunk(Chunk chunk, ChunkWipeOptions options) {
        var wipe = bridge.wipe;
        if (wipe == null || !bridge.active("FAST_WIPE")) {
            return null;
        }
        boolean replaced = false;
        try {
            Object handle = bridge.core.handle(chunk);
            Object world = bridge.core.world().invoke(chunk.getWorld());
            Object[] sections = (Object[]) bridge.core.sections().invoke(handle);
            Object air = wipe.defaultState().invoke(wipe.air().invoke());
            Object[] empty = new Object[sections.length];
            for (int i = 0; i < sections.length; i++) {
                Object palette = single(wipe.emptyPalette(), wipe.strategy(),
                        wipe.states().invoke(sections[i]), air);
                empty[i] = wipe.emptySection().invoke(palette, wipe.biomes().invoke(sections[i]));
            }
            var update = prepareUpdate(wipe.updates(), handle, world);
            Object poiManager = wipe.poiManager().invoke(world);
            Predicate<Object> any = ignored -> true;
            int x = chunk.getX() << 4;
            int z = chunk.getZ() << 4;
            Object area = wipe.boundingBox().invoke(x, chunk.getWorld().getMinHeight(), z, x + 15,
                    chunk.getWorld().getMaxHeight() - 1, z + 15);
            wipe.clearArea().invoke(wipe.blockTicks().invoke(world), area);
            wipe.clearArea().invoke(wipe.fluidTicks().invoke(world), area);
            try (Stream<?> records = (Stream<?>) wipe.pois().invoke(poiManager, any, update.position(), wipe.occupancy())) {
                for (Object record : records.toList()) {
                    wipe.removePoi().invoke(poiManager, wipe.poiPos().invoke(record));
                }
            }
            for (Object pos : List.copyOf((Collection<?>) wipe.entityPositions().invoke(handle))) {
                wipe.removeEntity().invoke(handle, pos);
            }
            Object[] post = (Object[]) wipe.postProcessing().invoke(handle);
            java.util.Arrays.fill(post, null);
            System.arraycopy(empty, 0, sections, 0, empty.length);
            replaced = true;
            if (options.resetBiome() != null) {
                var fill = new BiomeFillOptions(x, chunk.getWorld().getMinHeight(), z, x + 15,
                        chunk.getWorld().getMaxHeight() - 1, z + 15, options.resetBiome(), false, false, false);
                if (!fillBiomes(chunk, fill)) {
                    PurePaperApiWorldOps.fillBiomes(chunk, fill);
                }
            }
            return finishUpdate(wipe.updates(), handle, update).whenComplete((ignored, error) -> {
                if (error != null) {
                    bridge.disable("FAST_WIPE", error);
                }
            });
        } catch (Throwable error) {
            bridge.disable("FAST_WIPE", error);
            return replaced ? CompletableFuture.failedFuture(error) : null;
        }
    }

    public boolean canWriteBlocks() {
        return bridge.active("FAST_BULK_SET");
    }

    @Override
    public @Nullable CompletableFuture<Void> writeBlocks(Chunk chunk, List<BulkBlockPlan.BlockWrite> blocks) {
        var bulk = bridge.bulk;
        if (bulk == null || !bridge.active("FAST_BULK_SET") || blocks.isEmpty()) {
            return null;
        }
        World world = chunk.getWorld();
        int minY = world.getMinHeight();
        Set<Long> positions = new HashSet<>();
        for (var block : blocks) {
            Material material = block.data().getMaterial();
            // Section writes are restricted to inert full cubes in empty positions.
            if (!inert(material) || block.x() >> 4 != chunk.getX() || block.z() >> 4 != chunk.getZ()
                    || block.y() < minY || block.y() >= world.getMaxHeight()
                    || !positions.add((((long) block.y()) << 8) | ((block.x() & 15) << 4) | (block.z() & 15))
                    || !chunk.getBlock(block.x() & 15, block.y(), block.z() & 15).getType().isAir()) {
                return null;
            }
        }
        boolean written = false;
        try {
            Object handle = bridge.core.handle(chunk);
            Object[] sections = (Object[]) bridge.core.sections().invoke(handle);
            PreparedUpdate update = prepareUpdate(bulk.updates(), handle, bridge.core.world().invoke(world));
            Object[] states = new Object[blocks.size()];
            for (int i = 0; i < blocks.size(); i++) {
                states[i] = bulk.state().invoke(blocks.get(i).data());
            }
            Set<Object> changed = new HashSet<>();
            for (int i = 0; i < blocks.size(); i++) {
                var block = blocks.get(i);
                Object section = sections[(block.y() - minY) >> 4];
                written = true;
                bulk.write().invoke(section, block.x() & 15, block.y() & 15, block.z() & 15, states[i], true);
                changed.add(section);
            }
            for (Object section : changed) {
                bulk.recalc().invoke(section);
            }
            return finishUpdate(bulk.updates(), handle, update).thenCompose(ignored -> refreshWrittenChunk(chunk))
                    .whenComplete((ignored, error) -> {
                        if (error != null) {
                            bridge.disable("FAST_BULK_SET", error);
                        }
                    });
        } catch (Throwable error) {
            bridge.disable("FAST_BULK_SET", error);
            return written ? CompletableFuture.failedFuture(error) : null;
        }
    }

    private record PreparedUpdate(Object engine, Object position, Map<?, ?> heightmaps, Set<?> types) {}

    private static PreparedUpdate prepareUpdate(PaperReflectiveBridge.Updates updates, Object handle, Object world)
            throws Throwable {
        Object light = updates.lightEngine().invoke(world);
        updates.relight().type().parameterType(0).cast(light);
        Map<?, ?> maps = (Map<?, ?>) updates.heightmaps().invoke(handle);
        return new PreparedUpdate(light, updates.chunkPos().invoke(handle), maps, Set.copyOf(maps.keySet()));
    }

    private CompletableFuture<Void> finishUpdate(PaperReflectiveBridge.Updates operations, Object handle,
                                                 PreparedUpdate update) throws Throwable {
        bridge.core.markUnsaved().invoke(handle);
        update.heightmaps().clear();
        operations.prime().invoke(handle, update.types());
        var completed = new CompletableFuture<Void>();
        if (scheduler == null || PaperRuntime.isFolia()) {
            relight(operations.relight(), update.engine(), Map.of(update.position(), List.of(completed)));
        } else {
            synchronized (relightBatches) {
                var batch = relightBatches.get(update.engine());
                if (batch == null) {
                    batch = new LinkedHashMap<>();
                    relightBatches.put(update.engine(), batch);
                    try {
                        scheduler.runGlobalLater(() -> {
                            Map<Object, List<CompletableFuture<Void>>> work;
                            synchronized (relightBatches) {
                                work = relightBatches.remove(update.engine());
                            }
                            relight(operations.relight(), update.engine(), work);
                        }, 1L);
                    } catch (RuntimeException error) {
                        relightBatches.remove(update.engine());
                        completed.completeExceptionally(error);
                    }
                }
                batch.computeIfAbsent(update.position(), ignored -> new ArrayList<>()).add(completed);
            }
        }
        return completed.orTimeout(45, TimeUnit.SECONDS);
    }

    private static void relight(MethodHandle relight, Object engine, Map<Object, List<CompletableFuture<Void>>> batch) {
        try {
            Set<Object> visited = java.util.concurrent.ConcurrentHashMap.newKeySet();
            Consumer<Object> visit = visited::add;
            IntConsumer done = count -> batch.forEach((position, futures) -> {
                if (visited.contains(position)) {
                    futures.forEach(future -> future.complete(null));
                } else {
                    futures.forEach(future -> future.completeExceptionally(
                            new IllegalStateException("Lighting engine skipped modified chunk")));
                }
            });
            relight.invoke(engine, batch.keySet(), visit, done);
        } catch (Throwable error) {
            batch.values().forEach(futures -> futures.forEach(future -> future.completeExceptionally(error)));
        }
    }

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

    private static Object single(MethodHandle constructor, MethodHandle strategy,
                                 Object previous, Object value) throws Throwable {
        Object grouping = strategy.invoke(previous);
        return constructor.invoke(value, grouping);
    }

    private static boolean inert(Material material) {
        return switch (material) {
            case STONE, COBBLESTONE, DEEPSLATE, COBBLED_DEEPSLATE, ANDESITE, DIORITE, GRANITE,
                    POLISHED_ANDESITE, POLISHED_DIORITE, POLISHED_GRANITE, BRICKS, STONE_BRICKS,
                    NETHERRACK, END_STONE, BLACKSTONE, TUFF, CALCITE, OBSIDIAN -> true;
            default -> false;
        };
    }
}
