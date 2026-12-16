package com.aether.protection.sandbox;

import com.aether.protection.sandbox.TempBlockService.ChunkKey;
import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Write-through cached Chunk-PDC managed special-block protection sandbox.
 * Negative-caches unmarked chunks so explosion/piston/burn/column scans perform zero JSON parsing.
 */
public final class ManagedBlockService implements Listener {

    /** Protection and matching policy for a named managed block class. */
    public record ManagedBlockPolicy(
            String id,
            List<String> externalBlocks,
            List<String> vanillaBlocks,
            boolean protectPiston,
            boolean protectExplosion,
            boolean protectBurn
    ) {
        public ManagedBlockPolicy(
                String id,
                List<String> externalBlocks,
                List<String> vanillaBlocks,
                boolean protectPiston,
                boolean protectExplosion
        ) {
            this(id, externalBlocks, vanillaBlocks, protectPiston, protectExplosion, true);
        }

        public ManagedBlockPolicy {
            id = Objects.requireNonNull(id, "id").trim().toLowerCase(Locale.ROOT);
            externalBlocks = externalBlocks != null ? List.copyOf(externalBlocks) : List.of();
            vanillaBlocks = vanillaBlocks != null ? List.copyOf(vanillaBlocks) : List.of();
        }
    }

    /** Optional hook delegating external custom-block specs (e.g. {@code CustomBlockRegistry::matches}). */
    @FunctionalInterface
    public interface ExternalBlockMatcher {
        ExternalBlockMatcher NONE = (_, _) -> false;

        boolean matches(Block block, String externalSpec);
    }

    private record CompiledPolicy(ManagedBlockPolicy policy, Set<String> vanillaUpperNames) {}

    private static final Gson GSON = new Gson();
    private static final Type MAP_TYPE = new TypeToken<Map<String, String>>() {}.getType();

    private final NamespacedKey pdcKey;
    private final ExternalBlockMatcher externalMatcher;
    private volatile Map<String, CompiledPolicy> policiesById = Map.of();
    private final ConcurrentHashMap<ChunkKey, Map<String, String>> chunkCache = new ConcurrentHashMap<>();

    public ManagedBlockService(Plugin plugin) {
        this(plugin, "managed_blocks", ExternalBlockMatcher.NONE);
    }

    public ManagedBlockService(Plugin plugin, ExternalBlockMatcher externalMatcher) {
        this(plugin, "managed_blocks", externalMatcher);
    }

    public ManagedBlockService(Plugin plugin, String pdcKeyName, ExternalBlockMatcher externalMatcher) {
        this(new NamespacedKey(Objects.requireNonNull(plugin, "plugin"), Objects.requireNonNull(pdcKeyName, "pdcKeyName")),
                externalMatcher);
    }

    public ManagedBlockService(NamespacedKey pdcKey, ExternalBlockMatcher externalMatcher) {
        this.pdcKey = Objects.requireNonNull(pdcKey, "pdcKey");
        this.externalMatcher = externalMatcher != null ? externalMatcher : ExternalBlockMatcher.NONE;
    }

    public void reloadPolicies(Collection<ManagedBlockPolicy> policies) {
        if (policies == null || policies.isEmpty()) {
            this.policiesById = Map.of();
            return;
        }
        Map<String, CompiledPolicy> next = new HashMap<>(policies.size());
        for (ManagedBlockPolicy p : policies) {
            if (p == null || p.id().isEmpty()) continue;
            Set<String> vanilla = p.vanillaBlocks().isEmpty() ? Set.of() : new HashSet<>(p.vanillaBlocks().size());
            if (!p.vanillaBlocks().isEmpty()) {
                for (String v : p.vanillaBlocks()) {
                    if (v != null && !v.isBlank()) {
                        vanilla.add(v.trim().toUpperCase(Locale.ROOT));
                    }
                }
            }
            next.put(p.id(), new CompiledPolicy(p, Set.copyOf(vanilla)));
        }
        this.policiesById = Collections.unmodifiableMap(next);
    }

    public boolean hasPolicies() {
        return !policiesById.isEmpty();
    }

    public boolean mark(Block block, String rawId) {
        if (block == null) return false;
        Chunk chunk = block.getChunk();
        Map<String, String> map = getMutable(chunk);
        map.put(localKey(block), stripPrefix(rawId));
        writeChunkMap(chunk, map);
        return true;
    }

    public boolean unmark(Block block) {
        if (block == null) return false;
        Chunk chunk = block.getChunk();
        Map<String, String> map = getReadOnly(chunk);
        if (map.isEmpty()) return false;
        boolean removed = map.remove(localKey(block)) != null;
        if (removed) writeChunkMap(chunk, map);
        return removed;
    }

    public @Nullable String markedId(Block block) {
        if (block == null) return null;
        Map<String, String> map = getReadOnly(block.getChunk());
        return map.isEmpty() ? null : map.get(localKey(block));
    }

    public boolean matches(Block block, String rawId) {
        if (block == null || isAir(block.getType())) return false;
        String id = stripPrefix(rawId);
        if (id.equalsIgnoreCase(markedId(block))) return true;
        CompiledPolicy compiled = policiesById.get(id);
        if (compiled == null) return false;
        for (String ext : compiled.policy().externalBlocks()) {
            if (externalMatcher.matches(block, ext)) return true;
        }
        return !compiled.vanillaUpperNames().isEmpty()
                && compiled.vanillaUpperNames().contains(block.getType().name());
    }

    public void clearCache() {
        chunkCache.clear();
    }

    private boolean isPistonProtected(String id) {
        CompiledPolicy compiled = policiesById.get(id);
        return compiled == null || compiled.policy().protectPiston();
    }

    private boolean isExplosionProtected(Block block) {
        String id = markedId(block);
        if (id == null) return false;
        CompiledPolicy compiled = policiesById.get(id);
        return compiled == null || compiled.policy().protectExplosion();
    }

    private boolean isBurnProtected(Block block) {
        String id = markedId(block);
        if (id == null) return false;
        CompiledPolicy compiled = policiesById.get(id);
        return compiled == null || compiled.policy().protectBurn();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        unmark(event.getBlock());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        if (!handlePiston(event.getBlocks(), event.getDirection())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        if (!handlePiston(event.getBlocks(), event.getDirection())) event.setCancelled(true);
    }

    boolean handlePiston(List<Block> blocks, BlockFace dir) {
        record Shifted(Block src, String id) {}
        List<Shifted> toMove = null;
        for (Block b : blocks) {
            String id = markedId(b);
            if (id == null) continue;
            if (isPistonProtected(id)) return false;
            if (toMove == null) toMove = new ArrayList<>(4);
            toMove.add(new Shifted(b, id));
        }
        if (toMove != null) {
            Map<ChunkKey, Chunk> dirty = new LinkedHashMap<>(4);
            for (Shifted s : toMove) {
                Chunk c = s.src().getChunk();
                getReadOnly(c).remove(localKey(s.src()));
                dirty.putIfAbsent(ChunkKey.of(c), c);
            }
            for (Shifted s : toMove) {
                Block dst = s.src().getRelative(dir);
                Chunk c = dst.getChunk();
                getMutable(c).put(localKey(dst), s.id());
                dirty.putIfAbsent(ChunkKey.of(c), c);
            }
            for (var e : dirty.entrySet()) {
                Map<String, String> m = chunkCache.get(e.getKey());
                if (m != null) writeChunkMap(e.getValue(), m);
            }
        }
        return true;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        event.blockList().removeIf(this::isExplosionProtected);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        event.blockList().removeIf(this::isExplosionProtected);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent event) {
        if (isBurnProtected(event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        chunkCache.remove(ChunkKey.of(event.getChunk()));
    }

    private Map<String, String> getReadOnly(Chunk chunk) {
        return chunkCache.computeIfAbsent(ChunkKey.of(chunk), _ -> {
            String raw = chunk.getPersistentDataContainer().get(pdcKey, PersistentDataType.STRING);
            if (raw == null || raw.isBlank()) return Map.of();
            try {
                Map<String, String> parsed = GSON.fromJson(raw, MAP_TYPE);
                return (parsed == null || parsed.isEmpty()) ? Map.of() : new LinkedHashMap<>(parsed);
            } catch (RuntimeException ex) {
                return Map.of();
            }
        });
    }

    private Map<String, String> getMutable(Chunk chunk) {
        Map<String, String> cur = getReadOnly(chunk);
        if (cur instanceof LinkedHashMap<String, String>) return cur;
        Map<String, String> mutable = new LinkedHashMap<>();
        chunkCache.put(ChunkKey.of(chunk), mutable);
        return mutable;
    }

    private void writeChunkMap(Chunk chunk, Map<String, String> map) {
        PersistentDataContainer pdc = chunk.getPersistentDataContainer();
        if (map.isEmpty()) {
            pdc.remove(pdcKey);
            chunkCache.put(ChunkKey.of(chunk), Map.of());
        } else {
            pdc.set(pdcKey, PersistentDataType.STRING, GSON.toJson(map));
        }
    }

    public static String localKey(Block b) {
        return localKey(b.getX(), b.getY(), b.getZ());
    }

    public static String localKey(int x, int y, int z) {
        return (x & 15) + "," + y + "," + (z & 15);
    }

    private static boolean isAir(@Nullable Material m) {
        return m == null || m == Material.AIR || m == Material.CAVE_AIR || m == Material.VOID_AIR;
    }

    private static String stripPrefix(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        return s.startsWith("managed:") ? s.substring("managed:".length()) : s;
    }
}
