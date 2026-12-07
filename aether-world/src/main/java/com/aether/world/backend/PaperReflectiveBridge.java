package com.aether.world.backend;

import com.aether.world.WorldEngineDiagnostics;
import org.bukkit.block.Biome;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Predicate;

public final class PaperReflectiveBridge {
    private static final String CHUNK = "net.minecraft.world.level.chunk.";
    private static final String LEVEL = "net.minecraft.world.level.";
    static final String HEIGHTMAP_CLASS = LEVEL + "levelgen.Heightmap";
    private static final String CRAFT = "org.bukkit.craftbukkit.";
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

    record Core(MethodHandle world, MethodHandle chunk, Object fullStatus, MethodHandle sections,
                MethodHandle markUnsaved, Class<?> chunkType, Class<?> sectionType) {
        Object handle(org.bukkit.Chunk bukkit) throws Throwable {
            return chunk.invoke(bukkit, fullStatus);
        }
    }

    record Biomes(MethodHandle holder, MethodHandle palettes, MethodHandle set, MethodHandle paletteField,
                  MethodHandle singleValue, MethodHandle strategy) {}

    record Counts(MethodHandle states, MethodHandle count, MethodHandle block, MethodHandle material,
                  Class<?> consumer) {}

    record Updates(MethodHandle heightmaps, MethodHandle prime, MethodHandle chunkPos, MethodHandle lightEngine,
                   MethodHandle relight) {}

    record Wipe(MethodHandle states, MethodHandle biomes, MethodHandle emptySection, MethodHandle emptyPalette,
                MethodHandle strategy, MethodHandle air, MethodHandle defaultState,
                MethodHandle entityPositions, MethodHandle removeEntity, MethodHandle blockTicks,
                MethodHandle fluidTicks, MethodHandle clearArea, MethodHandle boundingBox, MethodHandle poiManager,
                MethodHandle pois, MethodHandle poiPos, MethodHandle removePoi, Object occupancy,
                MethodHandle postProcessing, Updates updates) {}

    record Bulk(MethodHandle state, MethodHandle write, MethodHandle recalc, Updates updates) {}

    @FunctionalInterface
    private interface Probe<T> {
        T bind() throws Throwable;
    }

    final Core core;
    final Biomes biomes;
    final Counts counts;
    final Wipe wipe;
    final Bulk bulk;
    private final Map<String, String> capabilities = new java.util.concurrent.ConcurrentHashMap<>();

    public PaperReflectiveBridge(boolean enabled) {
        core = probe("CORE_CHUNK", enabled, PaperReflectiveBridge::bindCore);
        biomes = probe("FAST_BIOME", core != null, PaperReflectiveBridge::bindBiome);
        counts = probe("FAST_COUNT", core != null, PaperReflectiveBridge::bindCounts);
        wipe = probe("FAST_WIPE", core != null, PaperReflectiveBridge::bindWipe);
        bulk = probe("FAST_BULK_SET", core != null, PaperReflectiveBridge::bindBulk);
    }

    private <T> T probe(String capability, boolean enabled, Probe<T> probe) {
        if (!enabled) {
            capabilities.put(capability, "API fallback");
            return null;
        }
        try {
            T bound = probe.bind();
            capabilities.put(capability, "ACTIVE");
            return bound;
        } catch (Throwable error) {
            disable(capability, error);
            return null;
        }
    }

    boolean active(String capability) {
        return "ACTIVE".equals(capabilities.get(capability));
    }

    void disable(String capability, Throwable error) {
        capabilities.put(capability, "API fallback (" + error.getClass().getSimpleName() + ": "
                + String.valueOf(error.getMessage()) + ")");
    }

    public WorldEngineDiagnostics diagnostics() {
        boolean fast = capabilities.entrySet().stream()
                .anyMatch(entry -> !"CORE_CHUNK".equals(entry.getKey()) && "ACTIVE".equals(entry.getValue()));
        return new WorldEngineDiagnostics(fast ? "paper-reflective" : "paper-api", new LinkedHashMap<>(capabilities));
    }

    private static Core bindCore() throws Throwable {
        Class<?> craftChunk = type(CRAFT + "CraftChunk");
        Class<?> access = type(CHUNK + "LevelChunk");
        Class<?> status = type(CHUNK + "status.ChunkStatus");
        MethodHandle chunk = method(craftChunk, "getHandle", status);
        return new Core(method(type(CRAFT + "CraftWorld"), "getHandle"), chunk,
                fieldGetter(status, "FULL").invoke(),
                method(access, "getSections"), method(access, "markUnsaved"), access,
                type(CHUNK + "LevelChunkSection"));
    }

    private static Biomes bindBiome() throws Throwable {
        Class<?> section = type(CHUNK + "LevelChunkSection");
        Class<?> palette = type(CHUNK + "PalettedContainer");
        return new Biomes(method(type(CRAFT + "block.CraftBiome"), "bukkitToMinecraftHolder", Biome.class),
                method(section, "getBiomes"), method(palette, "set", int.class, int.class, int.class, Object.class),
                fieldSetter(section, "biomes"), paletteConstructor(palette), fieldGetter(palette, "strategy"));
    }

    private static Counts bindCounts() throws Throwable {
        Class<?> section = type(CHUNK + "LevelChunkSection");
        Class<?> palette = type(CHUNK + "PalettedContainer");
        Class<?> consumer = type(CHUNK + "PalettedContainer$CountConsumer");
        Class<?> state = type(LEVEL + "block.state.BlockState");
        return new Counts(method(section, "getStates"), method(palette, "count", consumer),
                method(state, "getBlock"), method(type(CRAFT + "util.CraftMagicNumbers"), "getMaterial",
                type(LEVEL + "block.Block")), consumer);
    }

    private static Bulk bindBulk() throws Throwable {
        Class<?> section = type(CHUNK + "LevelChunkSection");
        return new Bulk(method(type(CRAFT + "block.data.CraftBlockData"), "getState"),
                method(section, "setBlockState", int.class, int.class, int.class, type(LEVEL + "block.state.BlockState"),
                        boolean.class), method(section, "recalcBlockCounts"), bindUpdates());
    }

    private static Wipe bindWipe() throws Throwable {
        Class<?> section = type(CHUNK + "LevelChunkSection");
        Class<?> palette = type(CHUNK + "PalettedContainer");
        Class<?> chunk = type(CHUNK + "LevelChunk");
        Class<?> level = type("net.minecraft.server.level.ServerLevel");
        Class<?> blockPos = type("net.minecraft.core.BlockPos");
        Class<?> bounds = type(LEVEL + "levelgen.structure.BoundingBox");
        Class<?> poi = type("net.minecraft.world.entity.ai.village.poi.PoiManager");
        Class<?> occupancy = type("net.minecraft.world.entity.ai.village.poi.PoiManager$Occupancy");
        Class<?> record = type("net.minecraft.world.entity.ai.village.poi.PoiRecord");
        MethodHandle paletteCtor = paletteConstructor(palette);
        return new Wipe(method(section, "getStates"), method(section, "getBiomes"),
                sectionConstructor(section, palette),
                paletteCtor,
                fieldGetter(palette, "strategy"), fieldGetter(type(LEVEL + "block.Blocks"), "AIR"),
                method(type(LEVEL + "block.Block"), "defaultBlockState"), method(chunk, "getBlockEntitiesPos"),
                method(chunk, "removeBlockEntity", blockPos), method(level, "getBlockTicks"),
                method(level, "getFluidTicks"), method(type("net.minecraft.world.ticks.LevelTicks"), "clearArea", bounds),
                LOOKUP.unreflectConstructor(bounds.getConstructor(int.class, int.class, int.class,
                        int.class, int.class, int.class)),
                method(level, "getPoiManager"), method(poi, "getInChunk", Predicate.class, type(LEVEL + "ChunkPos"), occupancy),
                method(record, "getPos"), method(poi, "remove", blockPos), occupancy.getField("ANY").get(null),
                method(chunk, "getPostProcessing"), bindUpdates());
    }

    private static Updates bindUpdates() throws Throwable {
        Class<?> chunk = type(CHUNK + "ChunkAccess");
        Class<?> source = type("net.minecraft.server.level.ServerChunkCache");
        Class<?> server = type("net.minecraft.server.level.ServerLevel");
        MethodHandle levelSource = method(server, "getChunkSource");
        MethodHandle light = method(source, "getLightEngine");
        Class<?> threaded = type("net.minecraft.server.level.ThreadedLevelLightEngine");
        MethodHandle relight = method(threaded, "starlight$serverRelightChunks",
                Collection.class, Consumer.class, IntConsumer.class);
        return new Updates(fieldGetter(chunk, "heightmaps"), method(type(HEIGHTMAP_CLASS), "primeHeightmaps",
                chunk, Set.class), method(chunk, "getPos"), MethodHandles.filterReturnValue(levelSource, light), relight);
    }

    static MethodHandle sectionConstructor(Class<?> section, Class<?> palette) throws ReflectiveOperationException {
        return LOOKUP.unreflectConstructor(section.getConstructor(palette, palette));
    }

    private static MethodHandle paletteConstructor(Class<?> palette) throws ReflectiveOperationException {
        return LOOKUP.unreflectConstructor(palette.getConstructor(Object.class, type(CHUNK + "Strategy")));
    }

    static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, false, PaperReflectiveBridge.class.getClassLoader());
    }

    static MethodHandle method(Class<?> owner, String name, Class<?>... args) throws ReflectiveOperationException {
        Method method = owner.getMethod(name, args);
        return LOOKUP.unreflect(method);
    }

    static MethodHandle fieldGetter(Class<?> owner, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        return MethodHandles.privateLookupIn(owner, LOOKUP).unreflectGetter(field);
    }

    private static MethodHandle fieldSetter(Class<?> owner, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        return MethodHandles.privateLookupIn(owner, LOOKUP).unreflectSetter(field);
    }
}
