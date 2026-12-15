package com.aether.protection.sandbox;

import com.aether.protection.combat.CombatProtectionProbe;
import com.aether.protection.sandbox.TempBlockService.BlockKey;
import com.aether.protection.sandbox.TempBlockService.ChunkKey;
import com.aether.protection.sandbox.TempBlockService.JournalEntry;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class TempBlockServiceTest {

    @Test
    void journalRoundTripEmptyDeletionAndCorruptFallback(@TempDir Path dir) throws Exception {
        Path journal = dir.resolve("data/temp-blocks.json");
        UUID worldId = UUID.randomUUID();
        var entries = List.of(
                new JournalEntry(worldId.toString(), 10, 64, -17, "ICE", "minecraft:water[level=0]"),
                new JournalEntry(worldId.toString(), -1, 70, -1, "GLASS", "minecraft:air")
        );

        TempBlockService.writeJournalFile(journal, entries);
        assertTrue(Files.isRegularFile(journal));
        assertEquals(entries, TempBlockService.readJournalFile(journal));

        // Empty list deletes existing journal file cleanly
        TempBlockService.writeJournalFile(journal, List.of());
        assertFalse(Files.exists(journal));
        assertEquals(List.of(), TempBlockService.readJournalFile(journal));

        // Corrupt JSON gracefully returns empty list
        Files.createDirectories(journal.getParent());
        Files.writeString(journal, "{corrupt json", StandardCharsets.UTF_8);
        assertEquals(List.of(), TempBlockService.readJournalFile(journal));
    }

    @Test
    void loadJournalQueuesPendingRecoveryAndClosePersistsItBack(@TempDir Path dir) {
        Path journal = dir.resolve("recovery.json");
        UUID worldId = UUID.randomUUID();
        var validEntry = new JournalEntry(worldId.toString(), -17, 65, 33, "STONE", "minecraft:air");
        var invalidUuidEntry = new JournalEntry("not-a-uuid", 0, 64, 0, "STONE", "minecraft:air");
        TempBlockService.writeJournalFile(journal, List.of(validEntry, invalidUuidEntry));

        var probe = new CombatProtectionProbe(null, "test.bypass");
        var service = new TempBlockService(null, probe, journal);

        // Headless server (Bukkit.getServer() == null): valid entry deferred to pendingRecovery, bad UUID dropped
        assertEquals(1, service.loadJournal());
        assertEquals(1, service.pendingRecoveryCount());
        assertEquals(0, service.activeCount());

        // Closing re-persists pending recovery entries cleanly without NPE
        service.close();
        assertEquals(0, service.pendingRecoveryCount());
        assertEquals(List.of(validEntry), TempBlockService.readJournalFile(journal));
    }

    @Test
    void validatesGuardsAndNegativeChunkCoordinates() {
        UUID worldId = UUID.randomUUID();
        var negKey = new BlockKey(worldId, -1, 64, -17);
        assertEquals(new ChunkKey(worldId, -1, -2), negKey.chunkKey());

        var protection = new com.aether.protection.ProtectionService(
                org.slf4j.helpers.NOPLogger.NOP_LOGGER, "test.bypass");
        protection.addProvider((_, _, _) -> com.aether.protection.ProviderDecision.DENY);
        var probe = new CombatProtectionProbe(protection, "test.bypass");
        var service = new TempBlockService(null, probe, null);

        var world = (World) java.lang.reflect.Proxy.newProxyInstance(
                World.class.getClassLoader(), new Class<?>[]{World.class}, (_, method, _) -> switch (method.getName()) {
                    case "getUID" -> worldId;
                    case "getName" -> "world";
                    case "isChunkLoaded" -> false;
                    default -> method.getReturnType() == boolean.class ? false : null;
                });
        var player = (Player) java.lang.reflect.Proxy.newProxyInstance(
                Player.class.getClassLoader(), new Class<?>[]{Player.class}, (_, method, _) -> switch (method.getName()) {
                    case "getUniqueId" -> UUID.randomUUID();
                    case "hasPermission", "isOp" -> false;
                    default -> method.getReturnType() == boolean.class ? false : null;
                });

        assertFalse(service.place(player, null, Material.STONE, 20L, true));
        assertFalse(service.place(player, new Location(null, 0, 64, 0), Material.STONE, 20L, true));
        assertFalse(service.place(player, new Location(world, 0, 64, 0), null, 20L, true));
        assertFalse(service.place(player, new Location(world, 0, 64, 0), Material.STONE, 20L, true));
        assertFalse(service.isTempBlock(null));
        assertFalse(service.revert(negKey));
        service.close();
    }
}
