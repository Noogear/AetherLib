package com.aether.trigger.meta;

import org.bukkit.inventory.ItemStack;

@FunctionalInterface
public interface StudioManifestContributor {
    void contribute(Builder builder);

    interface Builder {
        void addSavedItem(String id, ItemStack stack);
        void putExtra(String key, Object value);
    }
}
