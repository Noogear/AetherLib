package com.aether.gui;

import com.aether.gui.inventory.SharedVirtualInventoryPool;
import io.papermc.paper.InternalAPIBridge;
import static org.mockito.Mockito.*;
import net.momirealms.sparrow.ui.inventory.VirtualInventory;
import net.momirealms.sparrow.ui.inventory.event.InventoryPostUpdateEvent;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;


import static org.junit.jupiter.api.Assertions.*;

class SharedVirtualInventoryPoolTest {
    @Test
    void leasesShareInventoryAndFreezeClearsTheLiveSlot() {
        var bridge = mock(InternalAPIBridge.class);
        when(bridge.createEmptyStack()).thenReturn(stack(Material.AIR, 0));
        try (var paper = mockStatic(InternalAPIBridge.class)) {
            paper.when(InternalAPIBridge::get).thenReturn(bridge);
            verifyLeases();
        }
    }

    private void verifyLeases() {

        var pool = new SharedVirtualInventoryPool<String>();
        var callbacks = new SharedVirtualInventoryPool.SlotCallbacks<String>() {
            @Override public VirtualInventory createInventory(String key) { return new VirtualInventory(1); }
            @Override public void onPlayerUpdate(String key, Player player, VirtualInventory inventory,
                                                  InventoryPostUpdateEvent event) {
                fail("Programmatic update reached the player callback");
            }
        };
        ItemStack item = stack(Material.PAPER, 1);
        try (var first = pool.acquire("key", callbacks); var second = pool.acquire("key", callbacks)) {
            assertSame(first.inventory(), second.inventory());
            assertEquals(1, pool.activeCount());
            pool.sync("key", inventory -> assertTrue(pool.replaceIfUnchanged(inventory, 0, null, item)));
            assertSame(item, first.inventory().itemAt(0));
            ItemStack[] removed = pool.invalidateAndFreeze("key");
            assertEquals(1, removed.length);
            assertSame(item, removed[0]);
            assertTrue(first.inventory().isEmpty());
            assertTrue(first.isFrozen());
            assertTrue(second.isFrozen());
            pool.sync("key", ignored -> fail("Frozen pool accepted a sync"));
            assertFalse(pool.isActive("key"));
            assertNull(pool.invalidateAndFreeze("key"));

            // Re-acquiring the same key while old frozen leases are still open must hand out a fresh inventory
            // and closing the old leases later must not evict the new active entry.
            try (var reopened = pool.acquire("key", callbacks)) {
                assertFalse(reopened.isFrozen());
                assertNotSame(first.inventory(), reopened.inventory());
                assertTrue(pool.isActive("key"));
                assertEquals(1, pool.activeCount());
                first.close();
                second.close();
                assertTrue(pool.isActive("key"));
                assertEquals(1, pool.activeCount());
            }
        }
        try (var next = pool.acquire("key", callbacks)) {
            assertFalse(next.isFrozen());
        }
        assertEquals(0, pool.activeCount());
    }
    private static ItemStack stack(Material material, int amount) {
        return new ItemStack() {
            @Override public Material getType() { return material; }
            @Override public int getAmount() { return amount; }
            @Override public int getMaxStackSize() { return 64; }
            @Override public boolean isEmpty() { return amount == 0; }
            @Override public ItemStack clone() { return this; }
            @Override public boolean isSimilar(ItemStack other) { return equals(other); }
            @Override public boolean equals(Object other) { return other == this; }
            @Override public int hashCode() { return System.identityHashCode(this); }
        };
    }
}
