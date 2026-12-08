package com.aether.world;

import com.aether.world.schematic.SpongeSchematicCodec;
import com.aether.world.schematic.SchematicBlockEntityCodec;
import com.aether.world.schematic.SnbtCodec;


import com.aether.world.AetherWorldEngine.PreviewBlock;
import com.aether.runtime.PaperRuntime;
import com.aether.world.api.ChunkWipeOptions;
import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.ChunkSnapshot;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Rotation;
import org.bukkit.World;
import org.bukkit.block.Banner;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.block.Sign;
import org.bukkit.block.Skull;
import org.bukkit.block.TrialSpawner;
import org.bukkit.block.banner.Pattern;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.block.spawner.SpawnerEntry;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntitySnapshot;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.entity.Villager;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootTable;
import org.bukkit.material.Colorable;
import org.bukkit.spawner.TrialSpawnerConfiguration;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Region clear, schematic capture, and preview operations extracted from {@link AetherWorldEngine}.
 */
final class PaperRegionOps {

    private final AetherWorldEngine engine;

    PaperRegionOps(AetherWorldEngine engine) {
        this.engine = engine;
    }

    public CompletableFuture<Void> clearRegion(
            World world,
            int minBlockX,
            int maxBlockX,
            int minBlockZ,
            int maxBlockZ,
            ChunkWipeOptions options
    ) {
        if (((minBlockX | minBlockZ) & 15) != 0 || ((maxBlockX & maxBlockZ) & 15) != 15
                || minBlockX > maxBlockX || minBlockZ > maxBlockZ) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Clear bounds must cover whole chunks"));
        }
        Deque<Long> queue = new ArrayDeque<>();
        if (options.dirtyChunks() != null) {
            queue.addAll(new java.util.LinkedHashSet<>(options.dirtyChunks()));
        } else {
            int minCx = minBlockX >> 4;
            int maxCx = maxBlockX >> 4;
            int minCz = minBlockZ >> 4;
            int maxCz = maxBlockZ >> 4;
            for (int cx = minCx; cx <= maxCx; cx++) {
                for (int cz = minCz; cz <= maxCz; cz++) {
                    queue.add(com.aether.runtime.spatial.BlockPos.packChunkKey(cx, cz));
                }
            }
        }
        queue.removeIf(key -> {
            int x = com.aether.runtime.spatial.BlockPos.unpackChunkX(key);
            int z = com.aether.runtime.spatial.BlockPos.unpackChunkZ(key);
            return x < (minBlockX >> 4) || x > (maxBlockX >> 4)
                    || z < (minBlockZ >> 4) || z > (maxBlockZ >> 4);
        });
        return engine.dispatcher.dispatch(world, queue, engine.config.clearChunksPerTick(),
                engine.config.clearTimeBudgetMs(), false, false, chunk -> {
                    prepareWipe(chunk);
                    CompletableFuture<Void> accelerated = engine.reflectiveOps.wipeChunk(chunk, options);
                    if (accelerated != null) {
                        return accelerated.thenCompose(ignored -> {
                            CompletableFuture<Void> done = new CompletableFuture<>();
                            Runnable finish = () -> {
                                try {
                                    finishWipe(world, chunk, options);
                                    done.complete(null);
                                } catch (Throwable error) {
                                    done.completeExceptionally(error);
                                }
                            };
                            if (engine.scheduler != null) {
                                engine.scheduler.runHereOrAtChunk(world, chunk.getX(), chunk.getZ(), finish);
                            } else {
                                finish.run();
                            }
                            return done;
                        });
                    }
                    CompletableFuture<Void> done = new CompletableFuture<>();
                    wipeSections(world, chunk, chunk.getChunkSnapshot(false, false, false), options, 0, done);
                    return done;
                });
    }

    static void prepareWipe(Chunk chunk) {
        for (BlockState state : chunk.getTileEntities(false)) {
            if (state instanceof org.bukkit.block.Chest chest) {
                chest.getBlockInventory().clear();
            } else if (state instanceof InventoryHolder holder) {
                holder.getInventory().clear();
            } else if (state instanceof org.bukkit.block.Jukebox jukebox) {
                jukebox.setRecord(null);
                jukebox.update(true, false);
            } else if (state instanceof org.bukkit.block.BrushableBlock brushable) {
                brushable.setItem(null);
                brushable.update(true, false);
            }
        }
        removeEntities(chunk);
    }

    private static void removeEntities(Chunk chunk) {
        for (Entity entity : chunk.getEntities()) {
            if (!(entity instanceof Player)) {
                entity.remove();
            }
        }
    }

    private void wipeSections(World world, Chunk chunk, ChunkSnapshot snapshot, ChunkWipeOptions options,
                              int section, CompletableFuture<Void> done) {
        try {
            int minY = world.getMinHeight();
            int maxY = world.getMaxHeight();
            int sections = (maxY - minY) >> 4;
            long started = System.nanoTime();
            BlockData air = null;
            int cx = chunk.getX();
            int cz = chunk.getZ();
            for (int s = section; s < sections; s++) {
                int y0 = minY + (s << 4);
                if (!snapshot.isSectionEmpty(s)) {
                    if (air == null) {
                        air = Material.AIR.createBlockData();
                    }
                    for (int y = y0; y < y0 + 16; y++) {
                        for (int z = 0; z < 16; z++) {
                            for (int x = 0; x < 16; x++) {
                                if (!snapshot.getBlockType(x, y, z).isAir()) {
                                    chunk.getBlock(x, y, z).setBlockData(air, false);
                                }
                            }
                        }
                    }
                }
                if (options.resetBiome() != null) {
                    for (int y = y0; y < y0 + 16; y += 4) {
                        for (int z = 0; z < 16; z += 4) {
                            for (int x = 0; x < 16; x += 4) {
                                world.setBiome((cx << 4) + x, y, (cz << 4) + z, options.resetBiome());
                            }
                        }
                    }
                }
                int budget = engine.config.clearTimeBudgetMs();
                if (engine.scheduler != null && budget > 0 && s + 1 < sections
                        && System.nanoTime() - started >= budget * 1_000_000L) {
                    int next = s + 1;
                    engine.scheduler.runAtChunkLater(world, cx, cz,
                            () -> wipeSections(world, chunk, snapshot, options, next, done), 1L);
                    return;
                }
            }
            finishWipe(world, chunk, options);
            done.complete(null);
        } catch (Throwable error) {
            done.completeExceptionally(error);
        }
    }

    private void finishWipe(World world, Chunk chunk, ChunkWipeOptions options) {
        int cx = chunk.getX();
        int cz = chunk.getZ();
        removeEntities(chunk);
        if (engine.config.clearCustomChunkData()) {
            var data = chunk.getPersistentDataContainer();
            for (var key : data.getKeys()) {
                if (!engine.config.preservedChunkDataNamespaces().contains(key.getNamespace())) {
                    data.remove(key);
                }
            }
        }
        if (world.getPlayersSeeingChunk(chunk).isEmpty()) {
            // Folia's unload request removes the generic load ticket and leaves global force-load tickets intact.
            if (options.unloadColdChunks() && (PaperRuntime.isFolia() || !world.isChunkForceLoaded(cx, cz))
                    && world.getPluginChunkTickets(cx, cz).isEmpty()) {
                world.unloadChunkRequest(cx, cz);
            }
        } else {
            world.refreshChunk(cx, cz);
        }
    }

    public CompletableFuture<Void> captureRegion(
            World world,
            int minBlockX,
            int minBlockY,
            int minBlockZ,
            int maxBlockX,
            int maxBlockY,
            int maxBlockZ,
            Path targetFile
    ) {
        return captureRegion(world, minBlockX, minBlockY, minBlockZ, maxBlockX, maxBlockY, maxBlockZ,
                targetFile, SchematicCaptureOptions.DEFAULT);
    }

    public CompletableFuture<Void> captureRegion(
            World world,
            int minBlockX,
            int minBlockY,
            int minBlockZ,
            int maxBlockX,
            int maxBlockY,
            int maxBlockZ,
            Path targetFile,
            SchematicCaptureOptions options
    ) {
        SchematicCaptureOptions opts = options != null ? options : SchematicCaptureOptions.DEFAULT;
        int width = maxBlockX - minBlockX + 1;
        int height = maxBlockY - minBlockY + 1;
        int length = maxBlockZ - minBlockZ + 1;
        long totalVolume = (long) width * (long) height * (long) length;
        if (width <= 0 || height <= 0 || length <= 0 || totalVolume <= 0 || totalVolume > 64_000_000L) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("Invalid region bounds"));
        }
        int volInt = (int) totalVolume;
        String[] capturedStates = new String[volInt];
        String[] capturedBiomes = opts.captureBiomes() ? new String[volInt] : null;
        List<SpongeSchematicCodec.ParsedBlockEntity> blockEntities = Collections.synchronizedList(new ArrayList<>());
        List<SpongeSchematicCodec.ParsedEntity> entities = Collections.synchronizedList(new ArrayList<>());

        int minCx = minBlockX >> 4;
        int maxCx = maxBlockX >> 4;
        int minCz = minBlockZ >> 4;
        int maxCz = maxBlockZ >> 4;
        List<CompletableFuture<Void>> chunkReads = new ArrayList<>();

        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                final int fcx = cx;
                final int fcz = cz;
                CompletableFuture<Void> chunkFuture = new CompletableFuture<>();
                world.getChunkAtAsync(fcx, fcz, true).whenComplete((chunk, err) -> {
                    if (err != null || chunk == null) {
                        chunkFuture.completeExceptionally(err != null ? err : new IllegalStateException("Chunk load failed"));
                        return;
                    }
                    Location anchor = new Location(world, (fcx << 4) + 8, minBlockY, (fcz << 4) + 8);
                    engine.scheduler.runAtLocation(anchor, () -> {
                        try {
                            int bx0 = Math.max(minBlockX, fcx << 4);
                            int bx1 = Math.min(maxBlockX, (fcx << 4) + 15);
                            int bz0 = Math.max(minBlockZ, fcz << 4);
                            int bz1 = Math.min(maxBlockZ, (fcz << 4) + 15);
                            for (int y = minBlockY; y <= maxBlockY; y++) {
                                int dy = y - minBlockY;
                                int yBase = dy * width * length;
                                for (int z = bz0; z <= bz1; z++) {
                                    int dz = z - minBlockZ;
                                    int zBase = yBase + dz * width;
                                    for (int x = bx0; x <= bx1; x++) {
                                        Block block = world.getBlockAt(x, y, z);
                                        int dx = x - minBlockX;
                                        Material mat = block.getType();
                                        capturedStates[zBase + dx] = (!opts.saveAir() && mat.isAir())
                                                ? "minecraft:air"
                                                : block.getBlockData().getAsString();
                                        if (opts.captureBiomes() && capturedBiomes != null) {
                                            capturedBiomes[zBase + dx] = world.getBiome(x, y, z).getKey().asString();
                                        }
                                        if (opts.captureBlockEntities() && !mat.isAir()) {
                                            captureBlockEntity(block, dx + opts.offsetX(), dy + opts.offsetY(), dz + opts.offsetZ(), blockEntities);
                                        }
                                    }
                                }
                            }
                            if (opts.captureEntities()) {
                                for (Entity e : chunk.getEntities()) {
                                    if (e instanceof Player) {
                                        continue;
                                    }
                                    Location el = e.getLocation();
                                    if (el.getX() < minBlockX || el.getX() > maxBlockX + 1
                                            || el.getY() < minBlockY || el.getY() > maxBlockY + 1
                                            || el.getZ() < minBlockZ || el.getZ() > maxBlockZ + 1) {
                                        continue;
                                    }
                                    captureEntity(e, el, minBlockX - opts.offsetX(), minBlockY - opts.offsetY(),
                                            minBlockZ - opts.offsetZ(), entities);
                                }
                            }
                            chunkFuture.complete(null);
                        } catch (Throwable ex) {
                            chunkFuture.completeExceptionally(ex);
                        }
                    });
                });
                chunkReads.add(chunkFuture);
            }
        }

        return CompletableFuture.allOf(chunkReads.toArray(CompletableFuture[]::new))
                .thenRunAsync(() -> {
                    try {
                        int trimMinX = 0, trimMaxX = width - 1;
                        int trimMinY = 0, trimMaxY = height - 1;
                        int trimMinZ = 0, trimMaxZ = length - 1;
                        if (!opts.saveAir()) {
                            int tMinX = width, tMinY = height, tMinZ = length;
                            int tMaxX = -1, tMaxY = -1, tMaxZ = -1;
                            for (int dy = 0; dy < height; dy++) {
                                int yBase = dy * width * length;
                                for (int dz = 0; dz < length; dz++) {
                                    int zBase = yBase + dz * width;
                                    for (int dx = 0; dx < width; dx++) {
                                        String st = capturedStates[zBase + dx];
                                        if (st != null && !SpongeSchematicCodec.isAirState(st)) {
                                            tMinX = Math.min(tMinX, dx);
                                            tMinY = Math.min(tMinY, dy);
                                            tMinZ = Math.min(tMinZ, dz);
                                            tMaxX = Math.max(tMaxX, dx);
                                            tMaxY = Math.max(tMaxY, dy);
                                            tMaxZ = Math.max(tMaxZ, dz);
                                        }
                                    }
                                }
                            }
                            if (tMaxX >= tMinX && tMaxY >= tMinY && tMaxZ >= tMinZ) {
                                trimMinX = tMinX;
                                trimMaxX = tMaxX;
                                trimMinY = tMinY;
                                trimMaxY = tMaxY;
                                trimMinZ = tMinZ;
                                trimMaxZ = tMaxZ;
                            }
                        }

                        int outW = trimMaxX - trimMinX + 1;
                        int outH = trimMaxY - trimMinY + 1;
                        int outL = trimMaxZ - trimMinZ + 1;
                        int outOffX = opts.offsetX() + trimMinX;
                        int outOffY = opts.offsetY() + trimMinY;
                        int outOffZ = opts.offsetZ() + trimMinZ;

                        Map<String, Integer> palette = new LinkedHashMap<>();
                        palette.put("minecraft:air", 0);
                        ByteArrayOutputStream blockBytes = new ByteArrayOutputStream(outW * outH * outL);

                        Map<String, Integer> biomePalette = capturedBiomes != null ? new LinkedHashMap<>() : null;
                        ByteArrayOutputStream bOut = capturedBiomes != null ? new ByteArrayOutputStream(outW * outH * outL) : null;

                        for (int dy = trimMinY; dy <= trimMaxY; dy++) {
                            int yBase = dy * width * length;
                            for (int dz = trimMinZ; dz <= trimMaxZ; dz++) {
                                int zBase = yBase + dz * width;
                                for (int dx = trimMinX; dx <= trimMaxX; dx++) {
                                    String state = capturedStates[zBase + dx];
                                    String key = state != null ? state : "minecraft:air";
                                    int pid = palette.computeIfAbsent(key, k -> palette.size());
                                    writeVarInt(blockBytes, pid);

                                    if (capturedBiomes != null && biomePalette != null && bOut != null) {
                                        String bKey = capturedBiomes[zBase + dx];
                                        String bk = bKey != null ? bKey : "minecraft:plains";
                                        int bid = biomePalette.computeIfAbsent(bk, ignored -> biomePalette.size());
                                        writeVarInt(bOut, bid);
                                    }
                                }
                            }
                        }

                        byte[] biomeBytes = bOut != null ? bOut.toByteArray() : null;

                        Map<String, Object> metadata = new LinkedHashMap<>();
                        metadata.put("AetherSpawnYaw", opts.yaw());
                        metadata.put("AetherSpawnPitch", opts.pitch());

                        SpongeSchematicCodec.writeSpongeV3(
                                targetFile, outW, outH, outL,
                                outOffX, outOffY, outOffZ,
                                palette, blockBytes.toByteArray(),
                                List.copyOf(blockEntities), List.copyOf(entities),
                                biomePalette, biomeBytes, metadata
                        );
                    } catch (IOException ex) {
                        throw new RuntimeException("Failed to write captured schematic", ex);
                    }
                }, engine.compute);
    }

    static void captureBlockEntity(
            Block block,
            int relX,
            int relY,
            int relZ,
            List<SpongeSchematicCodec.ParsedBlockEntity> out
    ) {
        BlockState state = block.getState(false);
        if (state instanceof InventoryHolder holder) {
            Inventory inv = holder.getInventory();
            List<Map<String, Object>> items = new ArrayList<>();
            for (int slot = 0; slot < inv.getSize(); slot++) {
                ItemStack stack = inv.getItem(slot);
                Map<String, Object> itemMap = SchematicBlockEntityCodec.serializeItemMap(slot, stack);
                if (itemMap != null) {
                    items.add(itemMap);
                }
            }
            if (!items.isEmpty()) {
                out.add(new SpongeSchematicCodec.ParsedBlockEntity(
                        relX, relY, relZ, block.getType().getKey().asString(), Map.of("Items", items)));
            }
        } else if (state instanceof Sign sign) {
            Map<String, Object> nbt = new LinkedHashMap<>();
            nbt.put("front_text", captureSignSide(sign.getSide(Side.FRONT)));
            nbt.put("back_text", captureSignSide(sign.getSide(Side.BACK)));
            nbt.put("is_waxed", sign.isWaxed() ? (byte) 1 : (byte) 0);
            out.add(new SpongeSchematicCodec.ParsedBlockEntity(relX, relY, relZ, "minecraft:sign", nbt));
        } else if (state instanceof TrialSpawner trial) {
            Map<String, Object> nbt = new LinkedHashMap<>();
            nbt.put("is_ominous", trial.isOminous() ? (byte) 1 : (byte) 0);
            nbt.put("target_cooldown_length", trial.getCooldownLength());
            nbt.put("required_player_range", trial.getRequiredPlayerRange());
            nbt.put("normal_config", captureTrialSpawnerConfig(trial.getNormalConfiguration()));
            nbt.put("ominous_config", captureTrialSpawnerConfig(trial.getOminousConfiguration()));
            out.add(new SpongeSchematicCodec.ParsedBlockEntity(relX, relY, relZ, "minecraft:trial_spawner", nbt));
        } else if (state instanceof CreatureSpawner spawner && spawner.getSpawnedType() != null) {
            Map<String, Object> nbt = new LinkedHashMap<>();
            nbt.put("SpawnData", Map.of("entity", Map.of("id", spawner.getSpawnedType().getKey().asString())));
            nbt.put("Delay", (short) spawner.getDelay());
            nbt.put("MinSpawnDelay", (short) spawner.getMinSpawnDelay());
            nbt.put("MaxSpawnDelay", (short) spawner.getMaxSpawnDelay());
            nbt.put("SpawnCount", (short) spawner.getSpawnCount());
            nbt.put("MaxNearbyEntities", (short) spawner.getMaxNearbyEntities());
            nbt.put("RequiredPlayerRange", (short) spawner.getRequiredPlayerRange());
            nbt.put("SpawnRange", (short) spawner.getSpawnRange());
            out.add(new SpongeSchematicCodec.ParsedBlockEntity(relX, relY, relZ, "minecraft:mob_spawner", nbt));
        } else if (state instanceof Banner banner && !banner.getPatterns().isEmpty()) {
            List<Map<String, Object>> patterns = new ArrayList<>();
            for (Pattern pat : banner.getPatterns()) {
                NamespacedKey patKey = RegistryAccess.registryAccess().getRegistry(RegistryKey.BANNER_PATTERN).getKey(pat.getPattern());
                if (patKey != null) {
                    patterns.add(Map.of(
                            "color", pat.getColor().name().toLowerCase(Locale.ROOT),
                            "pattern", patKey.asString()
                    ));
                }
            }
            out.add(new SpongeSchematicCodec.ParsedBlockEntity(
                    relX, relY, relZ, "minecraft:banner", Map.of("patterns", patterns)));
        } else if (state instanceof Skull skull && skull.getPlayerProfile() != null) {
            PlayerProfile profile = skull.getPlayerProfile();
            Map<String, Object> profileMap = new LinkedHashMap<>();
            if (profile.getId() != null) {
                profileMap.put("uuid", profile.getId().toString());
            }
            if (profile.getName() != null) {
                profileMap.put("name", profile.getName());
            }
            for (ProfileProperty prop : profile.getProperties()) {
                if ("textures".equals(prop.getName())) {
                    profileMap.put("texture", prop.getValue());
                    if (prop.getSignature() != null) {
                        profileMap.put("signature", prop.getSignature());
                    }
                    break;
                }
            }
            if (!profileMap.isEmpty()) {
                Map<String, Object> nbt = new LinkedHashMap<>();
                nbt.put("AetherSkullProfile", profileMap);
                if (profile.getName() != null) {
                    nbt.put("SkullOwner", profile.getName());
                }
                out.add(new SpongeSchematicCodec.ParsedBlockEntity(relX, relY, relZ, "minecraft:skull", nbt));
            }
        }
    }

    static Map<String, Object> captureTrialSpawnerConfig(TrialSpawnerConfiguration cfg) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("ticks_between_spawn", cfg.getDelay());
        map.put("spawn_range", cfg.getSpawnRange());
        map.put("total_mobs", cfg.getBaseSpawnsBeforeCooldown());
        map.put("simultaneous_mobs", cfg.getBaseSimultaneousEntities());
        map.put("total_mobs_added_per_player", cfg.getAdditionalSpawnsBeforeCooldown());
        map.put("simultaneous_mobs_added_per_player", cfg.getAdditionalSimultaneousEntities());
        if (!cfg.getPossibleRewards().isEmpty()) {
            List<Map<String, Object>> rewards = new ArrayList<>();
            for (Map.Entry<LootTable, Integer> e : cfg.getPossibleRewards().entrySet()) {
                rewards.add(Map.of(
                        "data", e.getKey().getKey().asString(),
                        "weight", e.getValue()
                ));
            }
            map.put("loot_tables_to_eject", rewards);
        }
        List<SpawnerEntry> potentials = cfg.getPotentialSpawns();
        if (!potentials.isEmpty()) {
            List<Map<String, Object>> list = new ArrayList<>(potentials.size());
            for (SpawnerEntry se : potentials) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("snapshot", se.getSnapshot().getAsString());
                entry.put("weight", se.getSpawnWeight());
                if (se.getSpawnRule() != null) {
                    entry.put("spawn_rule", se.getSpawnRule().serialize());
                }
                list.add(entry);
            }
            map.put("spawn_potentials", list);
        } else if (cfg.getSpawnedType() != null) {
            map.put("spawned_type", cfg.getSpawnedType().getKey().asString());
        }
        return map;
    }

    static Map<String, Object> captureSignSide(SignSide side) {
        List<String> msgs = new ArrayList<>(4);
        for (int i = 0; i < 4; i++) {
            msgs.add(GsonComponentSerializer.gson().serialize(side.line(i)));
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("messages", msgs);
        map.put("has_glowing_text", side.isGlowingText() ? (byte) 1 : (byte) 0);
        if (side.getColor() != null) {
            map.put("color", side.getColor().name().toLowerCase(Locale.ROOT));
        }
        return map;
    }

    static void captureEntity(
            Entity e,
            Location el,
            double originBaseX,
            double originBaseY,
            double originBaseZ,
            List<SpongeSchematicCodec.ParsedEntity> out
    ) {
        Map<String, Object> nbt = new LinkedHashMap<>();
        try {
            EntitySnapshot snapshot = e.createSnapshot();
            if (snapshot != null) {
                nbt.put("AetherSnapshot", snapshot.getAsString());
            }
        } catch (Throwable ignored) {
        }
        nbt.put("Rotation", List.of(el.getYaw(), el.getPitch()));
        Component customName = e.customName();
        if (customName != null) {
            nbt.put("CustomName", GsonComponentSerializer.gson().serialize(customName));
            nbt.put("CustomNameVisible", e.isCustomNameVisible() ? (byte) 1 : (byte) 0);
        }
        if (e.isSilent()) nbt.put("Silent", (byte) 1);
        if (e.isInvulnerable()) nbt.put("Invulnerable", (byte) 1);
        if (e.isGlowing()) nbt.put("Glowing", (byte) 1);
        if (!e.hasGravity()) nbt.put("NoGravity", (byte) 1);
        if (e instanceof Mob mob && !mob.isAware()) nbt.put("NoAI", (byte) 1);
        if (e instanceof Ageable ageable) {
            nbt.put("Age", ageable.getAge());
            nbt.put("IsBaby", !ageable.isAdult() ? (byte) 1 : (byte) 0);
        }
        if (e instanceof Colorable colorable && colorable.getColor() != null) {
            nbt.put("Color", (byte) colorable.getColor().ordinal());
        }
        if (e instanceof Tameable tameable && tameable.isTamed()) {
            nbt.put("Tamed", (byte) 1);
        }
        if (e instanceof Villager villager) {
            nbt.put("VillagerProfession", villager.getProfession().getKey().asString());
            nbt.put("VillagerType", villager.getVillagerType().getKey().asString());
            nbt.put("VillagerLevel", villager.getVillagerLevel());
        }
        if (e instanceof ArmorStand stand) {
            nbt.put("Small", stand.isSmall() ? (byte) 1 : (byte) 0);
            nbt.put("ShowArms", stand.hasArms() ? (byte) 1 : (byte) 0);
            nbt.put("NoBasePlate", !stand.hasBasePlate() ? (byte) 1 : (byte) 0);
            nbt.put("Marker", stand.isMarker() ? (byte) 1 : (byte) 0);
            nbt.put("Invisible", !stand.isVisible() ? (byte) 1 : (byte) 0);
            EntityEquipment eq = stand.getEquipment();
            if (eq != null) {
                Map<String, String> eqMap = new LinkedHashMap<>();
                for (EquipmentSlot slot : EquipmentSlot.values()) {
                    try {
                        ItemStack item = eq.getItem(slot);
                        byte[] bytes = item != null && !item.isEmpty() ? item.serializeAsBytes() : null;
                        if (bytes != null) {
                            eqMap.put(slot.name(), Base64.getEncoder().encodeToString(bytes));
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (!eqMap.isEmpty()) {
                    nbt.put("AetherEquipment", eqMap);
                }
            }
        }
        if (e instanceof ItemFrame frame) {
            ItemStack item = frame.getItem();
            byte[] bytes = item != null && !item.isEmpty() ? item.serializeAsBytes() : null;
            if (bytes != null) {
                nbt.put("AetherItemBytes", Base64.getEncoder().encodeToString(bytes));
            }
            nbt.put("ItemRotation", (byte) frame.getRotation().ordinal());
            nbt.put("Fixed", frame.isFixed() ? (byte) 1 : (byte) 0);
            nbt.put("Invisible", !frame.isVisible() ? (byte) 1 : (byte) 0);
        }

        out.add(new SpongeSchematicCodec.ParsedEntity(
                el.getX() - originBaseX,
                el.getY() - originBaseY,
                el.getZ() - originBaseZ,
                e.getType().getKey().asString(),
                nbt
        ));
    }

    static void writeVarInt(ByteArrayOutputStream out, int value) {
        int v = value;
        while ((v & ~0x7F) != 0) {
            out.write((v & 0x7F) | 0x80);
            v >>>= 7;
        }
        out.write(v);
    }

    public CompletableFuture<List<PreviewBlock>> readPreviewBlocks(Path schematicFile, int maxBlocks) {
        return CompletableFuture.supplyAsync(() -> {
            SpongeSchematicCodec.ParsedSchematic parsed = engine.loadCachedSchematic(schematicFile).parsed();
            int limit = Math.max(1, maxBlocks);
            List<PreviewBlock> out = new ArrayList<>(Math.min(limit, parsed.nonAirVoxels().size()));
            for (SpongeSchematicCodec.Voxel v : parsed.nonAirVoxels()) {
                if (out.size() >= limit) {
                    break;
                }
                out.add(new PreviewBlock(v.dx(), v.dy(), v.dz(), v.blockDataString()));
            }
            return Collections.unmodifiableList(out);
        }, engine.compute);
    }

    public CompletableFuture<Map<String, Integer>> analyzeBlockCounts(Path schematicFile) {
        return CompletableFuture.supplyAsync(() -> engine.loadCachedSchematic(schematicFile).blockCounts(), engine.compute);
    }



    @SuppressWarnings("UnstableApiUsage")
    boolean spawnParsedEntity(World world, AetherWorldEngine.PlacedEntity ent, int rotationDegrees) {
        try {
            Map<String, Object> nbt = ent.nbt();
            float yaw = 0.0f;
            float pitch = 0.0f;
            if (nbt.get("Rotation") instanceof List<?> rotList && rotList.size() >= 2) {
                yaw = AetherWorldEngine.asFloat(rotList.get(0), 0.0f) + rotationDegrees;
                pitch = AetherWorldEngine.asFloat(rotList.get(1), 0.0f);
            }
            Location loc = new Location(world, ent.worldX(), ent.worldY(), ent.worldZ(), yaw, pitch);

            if (nbt.get("AetherSnapshot") instanceof String snapStr && !snapStr.isBlank()) {
                try {
                    EntitySnapshot snap = Bukkit.getEntityFactory().createEntitySnapshot(snapStr);
                    Entity spawned = snap.createEntity(loc);
                    if (rotationDegrees != 0) {
                        spawned.setRotation(spawned.getYaw() + rotationDegrees, spawned.getPitch());
                    }
                    return true;
                } catch (Throwable ignored) {
                }
            }
            if (!nbt.isEmpty()) {
                try {
                    String snbt = SnbtCodec.toEntitySnbt(ent.id(), nbt);
                    EntitySnapshot snap = Bukkit.getEntityFactory().createEntitySnapshot(snbt);
                    Entity spawned = snap.createEntity(loc);
                    if (rotationDegrees != 0) {
                        spawned.setRotation(spawned.getYaw() + rotationDegrees, spawned.getPitch());
                    }
                    return true;
                } catch (Throwable ignored) {
                }
            }

            EntityType type = AetherWorldEngine.matchEntityType(ent.id());
            if (type == null || !type.isSpawnable()) {
                return false;
            }
            Entity spawned = world.spawnEntity(loc, type);

            if (nbt.get("CustomName") != null) {
                spawned.customName(SchematicBlockEntityCodec.parseJsonOrPlainComponent(String.valueOf(nbt.get("CustomName"))));
                if (nbt.get("CustomNameVisible") instanceof Number n && n.intValue() != 0) {
                    spawned.setCustomNameVisible(true);
                }
            }
            if (nbt.get("Silent") instanceof Number n && n.intValue() != 0) {
                spawned.setSilent(true);
            }
            if (nbt.get("Invulnerable") instanceof Number n && n.intValue() != 0) {
                spawned.setInvulnerable(true);
            }
            if (nbt.get("Glowing") instanceof Number n && n.intValue() != 0) {
                spawned.setGlowing(true);
            }
            if (nbt.get("NoGravity") instanceof Number n && n.intValue() != 0) {
                spawned.setGravity(false);
            }
            if (spawned instanceof Mob mob && nbt.get("NoAI") instanceof Number n && n.intValue() != 0) {
                mob.setAware(false);
            }
            if (spawned instanceof Ageable ageable) {
                if (nbt.get("Age") instanceof Number n) {
                    ageable.setAge(n.intValue());
                } else if (nbt.get("IsBaby") instanceof Number n && n.intValue() != 0) {
                    ageable.setBaby();
                }
            }
            if (spawned instanceof Colorable colorable && nbt.get("Color") instanceof Number n) {
                DyeColor[] values = DyeColor.values();
                int idx = n.intValue();
                if (idx >= 0 && idx < values.length) {
                    colorable.setColor(values[idx]);
                }
            }
            if (spawned instanceof Tameable tameable && nbt.get("Tamed") instanceof Number n) {
                tameable.setTamed(n.intValue() != 0);
            }
            if (spawned instanceof Villager villager) {
                if (nbt.get("VillagerProfession") instanceof String profKey) {
                    Villager.Profession prof = AetherWorldEngine.matchRegistry(RegistryKey.VILLAGER_PROFESSION, profKey);
                    if (prof != null) {
                        villager.setProfession(prof);
                    }
                }
                if (nbt.get("VillagerType") instanceof String typeKey) {
                    Villager.Type vType = AetherWorldEngine.matchRegistry(RegistryKey.VILLAGER_TYPE, typeKey);
                    if (vType != null) {
                        villager.setVillagerType(vType);
                    }
                }
                if (nbt.get("VillagerLevel") instanceof Number lvl) {
                    villager.setVillagerLevel(Math.max(1, Math.min(5, lvl.intValue())));
                }
            }
            if (spawned instanceof ArmorStand stand) {
                if (nbt.get("Small") instanceof Number n) stand.setSmall(n.intValue() != 0);
                if (nbt.get("ShowArms") instanceof Number n) stand.setArms(n.intValue() != 0);
                if (nbt.get("NoBasePlate") instanceof Number n) stand.setBasePlate(n.intValue() == 0);
                if (nbt.get("Marker") instanceof Number n) stand.setMarker(n.intValue() != 0);
                if (nbt.get("Invisible") instanceof Number n) stand.setVisible(n.intValue() == 0);
                if (nbt.get("AetherEquipment") instanceof Map<?, ?> eqMap) {
                    EntityEquipment eq = stand.getEquipment();
                    if (eq != null) {
                        for (Map.Entry<?, ?> e : eqMap.entrySet()) {
                            try {
                                EquipmentSlot slot = EquipmentSlot.valueOf(String.valueOf(e.getKey()));
                                if (e.getValue() instanceof String b64 && !b64.isBlank()) {
                                    byte[] raw = Base64.getDecoder().decode(b64);
                                    ItemStack restored = raw.length > 0 ? ItemStack.deserializeBytes(raw) : null;
                                    if (restored != null) {
                                        eq.setItem(slot, restored);
                                    }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            }
            if (spawned instanceof ItemFrame frame) {
                if (nbt.get("AetherItemBytes") instanceof String b64 && !b64.isBlank()) {
                    try {
                        byte[] raw = Base64.getDecoder().decode(b64);
                        ItemStack restored = raw.length > 0 ? ItemStack.deserializeBytes(raw) : null;
                        if (restored != null) {
                            frame.setItem(restored, false);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (nbt.get("ItemRotation") instanceof Number n) {
                    Rotation[] rots = Rotation.values();
                    int rIdx = Math.floorMod(n.intValue(), rots.length);
                    frame.setRotation(rots[rIdx]);
                }
                if (nbt.get("Fixed") instanceof Number n) frame.setFixed(n.intValue() != 0);
                if (nbt.get("Invisible") instanceof Number n) frame.setVisible(n.intValue() == 0);
            }
            return true;
        } catch (Throwable ex) {
            engine.plugin.getComponentLogger().warn("Failed to spawn schematic entity '{}' at {},{},{}: {}",
                    ent.id(), ent.worldX(), ent.worldY(), ent.worldZ(), ex.getMessage());
            return false;
        }
    }

}
