package com.aether.gui.menu;

import com.aether.gui.item.GuiItemSpec;
import com.aether.gui.item.GuiItems;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.pane.Structure;
import org.bukkit.Material;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe cache for immutable Sparrow-UI {@link Structure} matrices and strictly static
 * {@link Item} instances (such as border fillers and static decorative icons), safe to share
 * across all online viewers and clear on config reload.
 */
public final class GuiSharedCache {

    private final ConcurrentHashMap<List<String>, Structure> structures = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<StaticItemKey, Item> staticItems = new ConcurrentHashMap<>();

    public Structure structure(List<String> layoutRows) {
        Objects.requireNonNull(layoutRows, "layoutRows");
        List<String> key = List.copyOf(layoutRows);
        return structures.computeIfAbsent(key, rows -> Structure.of(rows.toArray(String[]::new)));
    }

    public Structure structure(String... layoutRows) {
        return structure(List.of(layoutRows));
    }

    /**
     * Returns a globally shared {@link Item} if {@code spec} is strictly static (contains no
     * viewer-dependent placeholders or dynamic head); otherwise returns {@code null} so the caller
     * builds a viewer-scoped {@code ItemProvider}.
     */
    public @Nullable Item staticItem(@Nullable GuiItemSpec spec, Material fallbackMaterial) {
        if (spec != null && !MenuIconSpec.isDisplayStatic(spec)) {
            return null;
        }
        Material mat = fallbackMaterial != null ? fallbackMaterial : Material.GRAY_STAINED_GLASS_PANE;
        StaticItemKey key = new StaticItemKey(spec, mat);
        return staticItems.computeIfAbsent(key, k ->
                Item.simple(GuiItems.fromSpec(k.spec(), k.fallback(), null, List.of(), false, null))
        );
    }

    public Item filler(Material material) {
        Material mat = material != null ? material : Material.GRAY_STAINED_GLASS_PANE;
        return staticItems.computeIfAbsent(
                new StaticItemKey(GuiItemSpec.filler(mat.name()), mat),
                k -> Item.simple(GuiItems.filler(k.fallback()))
        );
    }

    public void clear() {
        structures.clear();
        staticItems.clear();
    }

    private record StaticItemKey(@Nullable GuiItemSpec spec, Material fallback) {
    }
}
