package com.aether.gui.window;

import com.aether.hook.skin.SkinService;
import com.aether.hook.skin.SkinSource;
import com.aether.item.GuiItems;
import com.aether.item.ItemComponents;
import net.kyori.adventure.text.Component;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.ItemBuilder;
import net.momirealms.sparrow.ui.item.provider.ItemProvider;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.page.Tab;
import net.momirealms.sparrow.ui.visual.animation.AnimationDefinition;
import net.momirealms.sparrow.ui.visual.animation.AnimationHandle;
import net.momirealms.sparrow.ui.window.CartographyWindow;
import net.momirealms.sparrow.ui.window.FurnaceWindow;
import net.momirealms.sparrow.ui.window.Window;
import net.momirealms.sparrow.ui.window.WindowSession;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Slim Sparrow UI facade for lazy tabs, native Cartography/Furnace windows, async skin skulls,
 * and dirty-slot success ripples.
 */
public final class SparrowWindows {
    private SparrowWindows() {}

    public static <K> Tab<K> lazyTabs(Map<K, Supplier<? extends Pane>> factories, K initialTab) {
        return Tab.lazy(factories, initialTab);
    }

    public static CartographyWindow.Builder cartography(
            Component title, @Nullable Pane inputPane, @Nullable Pane resultPane, @Nullable Pane lowerPane) {
        var b = CartographyWindow.builder().setTitle(title)
                .setSessionKind(WindowSession.Kind.RETAINED_STACK).addModifier(w -> w.offhandFrozen(true));
        if (inputPane != null) b.setInputPane(inputPane);
        if (resultPane != null) b.setResultPane(resultPane);
        if (lowerPane != null) b.setLowerPane(lowerPane);
        return b;
    }

    public static FurnaceWindow.Builder furnace(
            Component title, @Nullable Pane inputPane, @Nullable Pane fuelPane, @Nullable Pane resultPane,
            double cookProgress, double fuelProgress) {
        var b = FurnaceWindow.builder().setTitle(title)
                .setCookProgress(clamp01(cookProgress)).setFuelProgress(clamp01(fuelProgress))
                .setSessionKind(WindowSession.Kind.RETAINED_STACK).addModifier(w -> w.offhandFrozen(true));
        if (inputPane != null) b.setInputPane(inputPane);
        if (fuelPane != null) b.setFuelPane(fuelPane);
        if (resultPane != null) b.setResultPane(resultPane);
        return b;
    }

    public static ItemBuilder asyncSkinHeadBuilder(
            @Nullable SkinService skinService, UUID ownerId, String ownerName,
            Component displayName, List<Component> lore) {
        ItemStack placeholder = GuiItems.button(Material.PLAYER_HEAD, displayName, lore, false);
        ItemBuilder builder = Item.builder();
        if (skinService == null) return builder.setItemProviderConstant(placeholder);
        var cached = skinService.resolveMirror(ownerId, ownerName);
        if (cached.isPresent()) {
            return builder.setItemProviderConstant(applySkin(placeholder, ownerId, ownerName, cached.get()));
        }
        ItemProvider asyncProvider = _ -> skinService.resolveAsync(new SkinSource.Mirror(), ownerId, ownerName)
                .thenApply(opt -> opt.map(skin -> applySkin(placeholder, ownerId, ownerName, skin)).orElse(placeholder))
                .exceptionally(_ -> placeholder);
        return builder.setItemProviderAsync(asyncProvider, placeholder);
    }

    private static ItemStack applySkin(ItemStack base, UUID ownerId, String ownerName, SkinService.ResolvedSkin skin) {
        ItemStack copy = base.clone();
        ItemComponents.setProfile(copy, skin.toBukkitProfile(ownerId, ownerName != null ? ownerName : "Player"));
        return copy;
    }

    public static @Nullable AnimationHandle playSuccessRipple(Window window, int[] slots) {
        if (window == null || slots == null || slots.length == 0) return null;
        return window.visual().play(AnimationDefinition.staggeredFrames(
                slots, 2L, 1L,
                List.of(GuiItems.filler(Material.YELLOW_STAINED_GLASS_PANE), GuiItems.filler(Material.LIME_STAINED_GLASS_PANE)),
                ItemStack.empty()));
    }

    private static double clamp01(double v) {
        return Double.isFinite(v) ? Math.max(0.0, Math.min(1.0, v)) : 0.0;
    }
}
