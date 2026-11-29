package com.aether.runtime.spatial;

import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;

import java.util.Objects;

/**
 * Ready-to-register Bukkit listener keeping a {@link LoadedChunkRegistry} synchronized with world
 * chunk load/unload lifecycle events.
 */
public final class LoadedChunkListener implements Listener {

    private final LoadedChunkRegistry registry;

    public LoadedChunkListener(LoadedChunkRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(ChunkLoadEvent event) {
        registry.markLoaded(event.getWorld().getName(), event.getChunk().getX(), event.getChunk().getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        registry.markUnloaded(event.getWorld().getName(), event.getChunk().getX(), event.getChunk().getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldUnload(WorldUnloadEvent event) {
        registry.removeWorld(event.getWorld().getName());
    }
}
