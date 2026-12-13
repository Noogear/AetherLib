package com.aether.trigger.filter;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.FallingBlock;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.Plugin;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Pure in-memory bounded tracker for player-placed blocks (no Chunk or Entity PDC writes).
 * Stores packed 64-bit coordinates per world with {@link #PLACED} for active blocks and the
 * break timestamp (ms) briefly retained so sibling MONITOR break listeners observe self-placed breaks.
 */
public final class PlacedBlockTracker implements Listener, AutoCloseable {

    public static final ScopedValue<Boolean> INTERNAL_BREAK = ScopedValue.newInstance();
    private static final Long PLACED = Long.MAX_VALUE;
    private static final long BREAK_STAMP_WINDOW_MS = 150L;
    private static final long MAX_BLOCKS_PER_WORLD = 262_144L;
    private static final Duration ENTRY_TTL = Duration.ofHours(6);

    private final LongSupplier clockMs;
    private final ConcurrentHashMap<UUID, Cache<Long, Long>> worlds = new ConcurrentHashMap<>();
    private final Cache<UUID, Boolean> fallingBlocks = Caffeine.newBuilder()
            .maximumSize(4_096)
            .expireAfterWrite(Duration.ofSeconds(30))
            .build();

    public PlacedBlockTracker(Plugin plugin) {
        this(System::currentTimeMillis);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    PlacedBlockTracker(LongSupplier clockMs) {
        this.clockMs = clockMs;
    }

    public static boolean isInternalBreak() {
        return INTERNAL_BREAK.isBound() && Boolean.TRUE.equals(INTERNAL_BREAK.get());
    }

    public static void runAsInternalBreak(Runnable work) {
        ScopedValue.where(INTERNAL_BREAK, Boolean.TRUE).run(work);
    }

    static long packPos(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
    }

    /** Single Caffeine lookup checking both active placement and the 150ms post-break retention stamp. */
    public boolean isPlayerPlaced(Block block) {
        return block != null && isPlayerPlaced(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
    }

    boolean isPlayerPlaced(UUID worldId, int x, int y, int z) {
        var entries = worlds.get(worldId);
        if (entries == null) return false;
        long key = packPos(x, y, z);
        Long state = entries.getIfPresent(key);
        if (state == null) return false;
        long value = state.longValue();
        if (value == Long.MAX_VALUE) return true;
        long elapsed = clockMs.getAsLong() - value;
        if (elapsed >= 0 && elapsed <= BREAK_STAMP_WINDOW_MS) return true;
        entries.asMap().remove(key, state);
        return false;
    }

    public boolean isPlaced(Block block) {
        return block != null && isPlaced(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
    }

    boolean isPlaced(UUID worldId, int x, int y, int z) {
        var entries = worlds.get(worldId);
        Long state = entries == null ? null : entries.getIfPresent(packPos(x, y, z));
        return state != null && state.longValue() == Long.MAX_VALUE;
    }

    public boolean wasPlacedRecently(Block block) {
        return block != null && wasPlacedRecently(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
    }

    boolean wasPlacedRecently(UUID worldId, int x, int y, int z) {
        var entries = worlds.get(worldId);
        if (entries == null) return false;
        long key = packPos(x, y, z);
        Long state = entries.getIfPresent(key);
        if (state == null || state.longValue() == Long.MAX_VALUE) return false;
        long elapsed = clockMs.getAsLong() - state;
        if (elapsed >= 0 && elapsed <= BREAK_STAMP_WINDOW_MS) return true;
        entries.asMap().remove(key, state);
        return false;
    }

    public void markPlaced(Block block) {
        if (block != null) markPlaced(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
    }

    void markPlaced(UUID worldId, int x, int y, int z) {
        worlds.computeIfAbsent(worldId, _ -> newWorldCache()).put(packPos(x, y, z), PLACED);
    }

    public boolean unmark(Block block) {
        return block != null && unmark(block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
    }

    boolean unmark(UUID worldId, int x, int y, int z) {
        var entries = worlds.get(worldId);
        return entries != null && entries.asMap().replace(packPos(x, y, z), PLACED, clockMs.getAsLong());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        markPlaced(event.getBlockPlaced());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        unmark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGrow(BlockGrowEvent event) {
        unmark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent event) {
        unmark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        shiftBlocks(event.getBlocks(), event.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        shiftBlocks(event.getBlocks(), event.getDirection());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFalling(EntityChangeBlockEvent event) {
        if (!(event.getEntity() instanceof FallingBlock fb)) return;
        if (event.getTo().isAir()) {
            if (unmark(event.getBlock())) fallingBlocks.put(fb.getUniqueId(), Boolean.TRUE);
        } else if (fallingBlocks.asMap().remove(fb.getUniqueId()) != null) {
            markPlaced(event.getBlock());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplosion(BlockExplodeEvent event) {
        clearBlocks(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplosion(EntityExplodeEvent event) {
        clearBlocks(event.blockList());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(WorldUnloadEvent event) {
        worlds.remove(event.getWorld().getUID());
    }

    private void clearBlocks(List<Block> blocks) {
        if (blocks.isEmpty()) return;
        var entries = worlds.get(blocks.getFirst().getWorld().getUID());
        if (entries == null) return;
        var map = entries.asMap();
        for (Block block : blocks) {
            map.remove(packPos(block.getX(), block.getY(), block.getZ()), PLACED);
        }
    }

    private void shiftBlocks(List<Block> blocks, BlockFace dir) {
        if (blocks.isEmpty()) return;
        var entries = worlds.get(blocks.getFirst().getWorld().getUID());
        if (entries == null) return;
        var map = entries.asMap();
        List<Block> moved = null;
        for (Block block : blocks) {
            Long state = map.get(packPos(block.getX(), block.getY(), block.getZ()));
            if (state != null && state.longValue() == Long.MAX_VALUE) {
                if (moved == null) moved = new ArrayList<>(blocks.size());
                moved.add(block);
            }
        }
        if (moved == null) return;
        Long now = clockMs.getAsLong();
        for (Block block : moved) {
            map.replace(packPos(block.getX(), block.getY(), block.getZ()), PLACED, now);
        }
        for (Block block : moved) {
            Block dst = block.getRelative(dir);
            map.put(packPos(dst.getX(), dst.getY(), dst.getZ()), PLACED);
        }
    }

    private static Cache<Long, Long> newWorldCache() {
        return Caffeine.newBuilder()
                .maximumSize(MAX_BLOCKS_PER_WORLD)
                .expireAfterWrite(ENTRY_TTL)
                .build();
    }

    @Override
    public void close() {
        HandlerList.unregisterAll(this);
        worlds.clear();
        fallingBlocks.invalidateAll();
    }
}
