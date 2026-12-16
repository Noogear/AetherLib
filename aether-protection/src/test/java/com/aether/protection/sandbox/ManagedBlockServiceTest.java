package com.aether.protection.sandbox;

import com.aether.protection.sandbox.ManagedBlockService.ManagedBlockPolicy;
import org.bukkit.Chunk;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ManagedBlockServiceTest {

    private static final class FakeWorld {
        final UUID id = UUID.randomUUID();
        final World world;
        final Map<Long, Chunk> chunks = new HashMap<>();
        final Map<Long, Map<NamespacedKey, Object>> pdcs = new HashMap<>();

        FakeWorld() {
            this.world = (World) Proxy.newProxyInstance(
                    World.class.getClassLoader(),
                    new Class<?>[]{World.class},
                    (_, method, _) -> "getUID".equals(method.getName()) ? id : null
            );
        }

        Chunk chunk(int cx, int cz) {
            long key = (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
            return chunks.computeIfAbsent(key, _ -> {
                Map<NamespacedKey, Object> store = pdcs.computeIfAbsent(key, _ -> new HashMap<>());
                PersistentDataContainer pdc = (PersistentDataContainer) Proxy.newProxyInstance(
                        PersistentDataContainer.class.getClassLoader(),
                        new Class<?>[]{PersistentDataContainer.class},
                        (_, method, args) -> switch (method.getName()) {
                            case "get" -> store.get(args[0]);
                            case "set" -> { store.put((NamespacedKey) args[0], args[2]); yield null; }
                            case "remove" -> { store.remove(args[0]); yield null; }
                            default -> null;
                        }
                );
                return (Chunk) Proxy.newProxyInstance(
                        Chunk.class.getClassLoader(),
                        new Class<?>[]{Chunk.class},
                        (_, method, _) -> switch (method.getName()) {
                            case "getWorld" -> world;
                            case "getX" -> cx;
                            case "getZ" -> cz;
                            case "getPersistentDataContainer" -> pdc;
                            default -> null;
                        }
                );
            });
        }

        Block block(int x, int y, int z, Material type) {
            Chunk c = chunk(x >> 4, z >> 4);
            return (Block) Proxy.newProxyInstance(
                    Block.class.getClassLoader(),
                    new Class<?>[]{Block.class},
                    (_, method, args) -> switch (method.getName()) {
                        case "getX" -> x;
                        case "getY" -> y;
                        case "getZ" -> z;
                        case "getType" -> type;
                        case "getChunk" -> c;
                        case "getRelative" -> {
                            BlockFace f = (BlockFace) args[0];
                            yield block(x + f.getModX(), y + f.getModY(), z + f.getModZ(), type);
                        }
                        default -> null;
                    }
            );
        }
    }

    @Test
    void markUnmarkPersistAndMatchWorkAcrossCacheEviction() {
        FakeWorld fw = new FakeWorld();
        var svc = new ManagedBlockService(new NamespacedKey("test", "managed_blocks"),
                (block, ext) -> "ce:altar".equals(ext) && block.getType() == Material.LODESTONE);
        svc.reloadPolicies(List.of(
                new ManagedBlockPolicy("altar", List.of("ce:altar"), List.of("ENCHANTING_TABLE"), true, true, true),
                new ManagedBlockPolicy("movable", List.of(), List.of(), false, false, false)
        ));

        Block b1 = fw.block(15, 64, 10, Material.STONE);
        assertNull(svc.markedId(b1));
        assertTrue(svc.mark(b1, "managed:altar"));
        assertEquals("altar", svc.markedId(b1));
        assertTrue(svc.matches(b1, "altar"));
        assertTrue(svc.matches(b1, "managed:altar"));

        // Evict in-memory cache and confirm PDC reload restores the mark
        svc.clearCache();
        assertEquals("altar", svc.markedId(b1));

        // Vanilla and external policy match without explicit PDC mark
        assertTrue(svc.matches(fw.block(0, 64, 0, Material.ENCHANTING_TABLE), "altar"));
        assertTrue(svc.matches(fw.block(1, 64, 0, Material.LODESTONE), "altar"));
        assertFalse(svc.matches(fw.block(2, 64, 0, Material.AIR), "altar"));

        // Piston protection blocks protected block
        assertFalse(svc.handlePiston(List.of(b1), BlockFace.EAST));

        // Piston shifts unprotected movable block across chunk boundary (x=15 -> x=16)
        Block movable = fw.block(15, 70, 10, Material.SLIME_BLOCK);
        svc.mark(movable, "movable");
        assertTrue(svc.handlePiston(List.of(movable), BlockFace.EAST));
        assertNull(svc.markedId(movable));
        Block shifted = fw.block(16, 70, 10, Material.SLIME_BLOCK);
        assertEquals("movable", svc.markedId(shifted));

        // Burn protection respects policy flag
        BlockBurnEvent burnProtected = new BlockBurnEvent(b1, null);
        svc.onBurn(burnProtected);
        assertTrue(burnProtected.isCancelled());

        BlockBurnEvent burnAllowed = new BlockBurnEvent(shifted, null);
        svc.onBurn(burnAllowed);
        assertFalse(burnAllowed.isCancelled());

        // Unmark cleans PDC entry
        assertTrue(svc.unmark(b1));
        assertNull(svc.markedId(b1));
        svc.clearCache();
        assertNull(svc.markedId(b1));
    }
}
