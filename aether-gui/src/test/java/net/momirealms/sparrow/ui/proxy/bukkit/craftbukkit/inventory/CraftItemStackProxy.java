package net.momirealms.sparrow.ui.proxy.bukkit.craftbukkit.inventory;

import org.bukkit.inventory.ItemStack;

// The server-side Sparrow proxy is generated at runtime.
public interface CraftItemStackProxy {
    Class<ItemStack> CLASS = ItemStack.class;
    CraftItemStackProxy INSTANCE = item -> item;

    Object unwrap(ItemStack item);
}
