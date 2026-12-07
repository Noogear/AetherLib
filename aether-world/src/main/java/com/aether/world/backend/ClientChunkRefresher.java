package com.aether.world.backend;

import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;

import java.lang.invoke.MethodHandle;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.aether.world.backend.PaperReflectiveBridge.fieldGetter;
import static com.aether.world.backend.PaperReflectiveBridge.method;
import static com.aether.world.backend.PaperReflectiveBridge.type;

/** Sends biome updates to clients already tracking the loaded chunk. */
public final class ClientChunkRefresher {
    private static final AtomicBoolean REPORTED_RUNTIME_FAILURE = new AtomicBoolean();

    private record Handles(MethodHandle worldHandle, MethodHandle chunkSource, MethodHandle chunkMap,
                           MethodHandle resendBiomes, MethodHandle chunkHandle, Object fullStatus) {
    }

    private static final class Native {
        private static final Handles HANDLES = bind();

        private static Handles bind() {
            try {
                var serverLevel = type("net.minecraft.server.level.ServerLevel");
                var chunkCache = type("net.minecraft.server.level.ServerChunkCache");
                var chunkMap = type("net.minecraft.server.level.ChunkMap");
                var status = type("net.minecraft.world.level.chunk.status.ChunkStatus");
                return new Handles(method(type("org.bukkit.craftbukkit.CraftWorld"), "getHandle"),
                        method(serverLevel, "getChunkSource"), fieldGetter(chunkCache, "chunkMap"),
                        method(chunkMap, "resendBiomesForChunks", List.class),
                        method(type("org.bukkit.craftbukkit.CraftChunk"), "getHandle", status),
                        fieldGetter(status, "FULL").invoke());
            } catch (Throwable failure) {
                Bukkit.getLogger().warning("Paper 26.3 biome refresh binding failed: " + failure);
                return null;
            }
        }
    }

    private ClientChunkRefresher() {
    }

    public static void refreshLoadedChunkOnOwningThread(World world, Chunk chunk) {
        if (world == null || chunk == null || chunk.getPlayersSeeingChunk().isEmpty()) return;
        Handles handles = Native.HANDLES;
        if (handles != null) {
            try {
                var level = handles.worldHandle().invoke(world);
                var source = handles.chunkSource().invoke(level);
                var chunkMap = handles.chunkMap().invoke(source);
                var nativeChunk = handles.chunkHandle().invoke(chunk, handles.fullStatus());
                handles.resendBiomes().invoke(chunkMap, List.of(nativeChunk));
                return;
            } catch (Throwable failure) {
                if (REPORTED_RUNTIME_FAILURE.compareAndSet(false, true)) {
                    Bukkit.getLogger().warning("Paper 26.3 biome refresh failed: " + failure);
                }
            }
        }
        refreshChunkFallback(world, chunk);
    }

    @SuppressWarnings("deprecation")
    private static void refreshChunkFallback(World world, Chunk chunk) {
        world.refreshChunk(chunk.getX(), chunk.getZ());
    }
}
