package com.aether.gui.window;

import com.aether.hook.skin.SkinService;
import com.aether.hook.skin.SkinSource;
import com.aether.item.GuiItems;
import net.kyori.adventure.text.Component;
import net.momirealms.sparrow.ui.inventory.SparrowInventory;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.ItemBuilder;
import net.momirealms.sparrow.ui.item.provider.ItemProvider;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.page.Tab;
import net.momirealms.sparrow.ui.state.ListSignal;
import net.momirealms.sparrow.ui.state.Signals;
import net.momirealms.sparrow.ui.visual.animation.AnimationDefinition;
import net.momirealms.sparrow.ui.visual.animation.AnimationHandle;
import net.momirealms.sparrow.ui.window.BlastFurnaceWindow;
import net.momirealms.sparrow.ui.window.CartographyWindow;
import net.momirealms.sparrow.ui.window.FurnaceWindow;
import net.momirealms.sparrow.ui.window.MerchantWindow;
import net.momirealms.sparrow.ui.window.NormalWindow;
import net.momirealms.sparrow.ui.window.Window;
import net.momirealms.sparrow.ui.window.WindowSession;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * High-level Sparrow UI facade exposing native special container windows, zero-NBT visual overlays,
 * async skin-backed skull providers, reactive online-player lists, lazy tabs, and lightweight
 * dirty-slot animations across all Aether plugins.
 */
public final class SparrowWindows {

    private SparrowWindows() {
    }

    /** Shared reactive online-player list backed by Sparrow UI's join/quit hooks. */
    public static ListSignal<Player> onlinePlayers() {
        return Signals.onlinePlayers();
    }

    /** Creates a lazily-instantiated multi-tab controller (zero flicker, single Window). */
    public static <K> Tab<K> lazyTabs(Map<K, Supplier<? extends Pane>> factories, K initialTab) {
        return Tab.lazy(factories, initialTab);
    }

    /** Creates a standard merged window taking over both chest and player inventory areas. */
    public static NormalWindow.Builder mergedWindow(Pane mergedPane, Component title) {
        return Window.mergedBuilder(mergedPane)
                .setTitle(title)
                .setSessionKind(WindowSession.Kind.RETAINED_STACK)
                .addModifier(w -> w.offhandFrozen(true));
    }

    /** Creates a split window with distinct upper and lower (player inventory) panes. */
    public static NormalWindow.Builder splitWindow(Pane upperPane, Pane lowerPane, Component title) {
        return Window.splitBuilder(upperPane, lowerPane)
                .setTitle(title)
                .setSessionKind(WindowSession.Kind.RETAINED_STACK)
                .addModifier(w -> w.offhandFrozen(true));
    }

    /** Creates a native Cartography Table window for live map previewing (AS-Maps). */
    public static CartographyWindow.Builder cartography(
            Component title,
            @Nullable Pane inputPane,
            @Nullable Pane resultPane,
            @Nullable Pane lowerPane
    ) {
        CartographyWindow.Builder b = CartographyWindow.builder()
                .setTitle(title)
                .setSessionKind(WindowSession.Kind.RETAINED_STACK)
                .addModifier(w -> w.offhandFrozen(true));
        if (inputPane != null) b.setInputPane(inputPane);
        if (resultPane != null) b.setResultPane(resultPane);
        if (lowerPane != null) b.setLowerPane(lowerPane);
        return b;
    }

    /** Creates a native Furnace window with live cook &amp; fuel progress bars. */
    public static FurnaceWindow.Builder furnace(
            Component title,
            @Nullable Pane inputPane,
            @Nullable Pane fuelPane,
            @Nullable Pane resultPane,
            double cookProgress,
            double fuelProgress
    ) {
        FurnaceWindow.Builder b = FurnaceWindow.builder()
                .setTitle(title)
                .setCookProgress(clamp01(cookProgress))
                .setFuelProgress(clamp01(fuelProgress))
                .setSessionKind(WindowSession.Kind.RETAINED_STACK)
                .addModifier(w -> w.offhandFrozen(true));
        if (inputPane != null) b.setInputPane(inputPane);
        if (fuelPane != null) b.setFuelPane(fuelPane);
        if (resultPane != null) b.setResultPane(resultPane);
        return b;
    }

    /** Creates a native Blast Furnace window with live progress bars. */
    public static BlastFurnaceWindow.Builder blastFurnace(
            Component title,
            @Nullable Pane inputPane,
            @Nullable Pane fuelPane,
            @Nullable Pane resultPane,
            double cookProgress,
            double fuelProgress
    ) {
        BlastFurnaceWindow.Builder b = BlastFurnaceWindow.builder()
                .setTitle(title)
                .setCookProgress(clamp01(cookProgress))
                .setFuelProgress(clamp01(fuelProgress))
                .setSessionKind(WindowSession.Kind.RETAINED_STACK)
                .addModifier(w -> w.offhandFrozen(true));
        if (inputPane != null) b.setInputPane(inputPane);
        if (fuelPane != null) b.setFuelPane(fuelPane);
        if (resultPane != null) b.setResultPane(resultPane);
        return b;
    }

    /** Creates a native Villager Merchant trade window. */
    public static MerchantWindow.Builder merchant(Component title, List<MerchantWindow.Trade> trades) {
        return MerchantWindow.builder()
                .setTitle(title)
                .setTrades(trades)
                .setSessionKind(WindowSession.Kind.RETAINED_STACK)
                .addModifier(w -> w.offhandFrozen(true));
    }

    /**
     * Attaches a zero-NBT visual overlay onto a {@link SparrowInventory}: displays computed
     * price/status lore to clients while keeping the underlying physical/virtual {@link ItemStack}
     * 100% clean when players extract items into their inventory.
     */
    public static void attachLoreOverlay(
            SparrowInventory inventory,
            Function<ItemStack, @Nullable List<Component>> extraLoreProvider
    ) {
        Objects.requireNonNull(inventory, "inventory");
        Objects.requireNonNull(extraLoreProvider, "extraLoreProvider");
        inventory.visual().setVisualizerItem(raw -> {
            if (raw == null || raw.getType().isAir()) {
                return raw;
            }
            List<Component> extra = extraLoreProvider.apply(raw);
            if (extra == null || extra.isEmpty()) {
                return raw;
            }
            ItemStack copy = raw.clone();
            ItemMeta meta = copy.getItemMeta();
            if (meta == null) {
                return raw;
            }
            List<Component> existing = meta.lore();
            List<Component> merged = new ArrayList<>((existing != null ? existing.size() : 0) + extra.size());
            if (existing != null) {
                merged.addAll(existing);
            }
            merged.addAll(extra);
            meta.lore(merged);
            copy.setItemMeta(meta);
            return copy;
        });
    }

    /**
     * Builds an async player skull {@link ItemBuilder} backed by {@link SkinService} so offline
     * member/visitor/contribution heads render immediately with a placeholder and seamlessly fill
     * in once profile textures resolve off the main thread.
     */
    public static ItemBuilder asyncSkinHeadBuilder(
            @Nullable SkinService skinService,
            UUID ownerId,
            String ownerName,
            Component displayName,
            List<Component> lore
    ) {
        ItemStack placeholder = GuiItems.button(Material.PLAYER_HEAD, displayName, lore, false);
        ItemBuilder builder = Item.builder();
        if (skinService == null) {
            return builder.setItemProviderConstant(placeholder);
        }
        var cached = skinService.resolveMirror(ownerId, ownerName);
        if (cached.isPresent()) {
            return builder.setItemProviderConstant(applySkin(placeholder, ownerId, ownerName, cached.get()));
        }
        ItemProvider asyncProvider = ctx -> skinService
                .resolveAsync(new SkinSource.Mirror(), ownerId, ownerName)
                .thenApply(opt -> opt.map(skin -> applySkin(placeholder, ownerId, ownerName, skin)).orElse(placeholder))
                .exceptionally(ex -> placeholder);
        return builder.setItemProviderAsync(asyncProvider, placeholder);
    }

    private static ItemStack applySkin(ItemStack base, UUID ownerId, String ownerName, SkinService.ResolvedSkin skin) {
        ItemStack copy = base.clone();
        ItemMeta meta = copy.getItemMeta();
        if (meta instanceof SkullMeta skull) {
            try {
                skull.setPlayerProfile(skin.toBukkitProfile(ownerId, ownerName != null ? ownerName : "Player"));
                copy.setItemMeta(skull);
            } catch (Throwable ignored) {
            }
        }
        return copy;
    }

    /** Plays a lightweight dirty-slot reveal wave across {@code slots}. */
    public static @Nullable AnimationHandle playReveal(Window window, int[] slots, long periodTicks, ItemStack coverItem) {
        if (window == null || slots == null || slots.length == 0) {
            return null;
        }
        return window.visual().play(AnimationDefinition.reveal(slots, Math.max(1L, periodTicks), coverItem));
    }

    /** Plays a golden/emerald staggered success ripple across {@code slots}. */
    public static @Nullable AnimationHandle playSuccessRipple(Window window, int[] slots) {
        if (window == null || slots == null || slots.length == 0) {
            return null;
        }
        ItemStack gold = GuiItems.filler(Material.YELLOW_STAINED_GLASS_PANE);
        ItemStack emerald = GuiItems.filler(Material.LIME_STAINED_GLASS_PANE);
        return window.visual().play(AnimationDefinition.staggeredFrames(
                slots, 2L, 1L, List.of(gold, emerald), ItemStack.empty()
        ));
    }

    /** Safe async navigation: discards result automatically if viewer closed or moved elsewhere. */
    public static CompletableFuture<Window> navigateAsync(Window current, CompletableFuture<Window> targetFuture) {
        return current.navigate(targetFuture);
    }

    private static double clamp01(double v) {
        if (!Double.isFinite(v)) return 0.0;
        return Math.max(0.0, Math.min(1.0, v));
    }
}
