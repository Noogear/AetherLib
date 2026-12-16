package com.aether.trigger.meta;

import org.bukkit.inventory.ItemStack;

import java.util.Collection;

@FunctionalInterface
public interface StudioManifestContributor {
    void contribute(Builder builder);

    interface Builder {
        void addSavedItem(String id, ItemStack stack);
        void putExtra(String key, Object value);

        default void addDialogIds(Collection<String> ids) {}
        default void addMenuIds(Collection<String> ids) {}
        default void addDialogActions(Collection<String> ids) {}
        default void addCanvasGlyphs(Collection<String> ids) {}
        default void addConfigSchema(String id, Object schema) {}
    }
}
