package com.aether.gui.window;

import com.aether.gui.menu.GuiWindow;
import com.aether.hook.skin.SkinService;
import com.aether.item.GuiItems;
import net.kyori.adventure.text.Component;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.ItemBuilder;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.item.provider.ItemProvider;
import net.momirealms.sparrow.ui.pane.Element;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.pane.page.Tab;
import net.momirealms.sparrow.ui.window.NormalWindow;
import net.momirealms.sparrow.ui.window.Window;
import net.momirealms.sparrow.ui.window.WindowSession;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Sparrow-free programmatic window builders for tabbed views, cartography map previews,
 * and furnace progress views.
 */
public final class AetherWindows {

    private AetherWindows() {}

    public record TabItem(
            Material material,
            @Nullable Component name,
            List<Component> lore,
            boolean glow,
            @Nullable UUID skullOwnerId,
            @Nullable String skullOwnerName,
            @Nullable Runnable onClick,
            @Nullable Supplier<CompletableFuture<Boolean>> guardedAsyncClick
    ) {
        public TabItem {
            lore = lore != null ? List.copyOf(lore) : List.of();
        }
    }

    public record TabSection(
            String id,
            Material tabMaterial,
            @Nullable Component tabName,
            List<Component> tabLore,
            boolean tabGlow,
            @Nullable Supplier<List<TabItem>> contentSupplier,
            @Nullable BiFunction<Integer, Integer, CompletableFuture<List<TabItem>>> asyncPageFetcher,
            @Nullable Supplier<Integer> asyncTotalCount
    ) {
        public TabSection {
            tabLore = tabLore != null ? List.copyOf(tabLore) : List.of();
        }
    }

    public record TabLabels(
            Component navBack,
            Component navPrevShort,
            Component navNextShort,
            BiFunction<Integer, Integer, Component> navPrevPage,
            BiFunction<Integer, Integer, Component> navNextPage,
            Component processing
    ) {}

    public static void openTabbedWindow(
            Player player,
            Component title,
            List<TabSection> tabs,
            @Nullable String initialTabId,
            @Nullable Runnable onBack,
            @Nullable SkinService skinService,
            Executor asyncExecutor,
            Consumer<Runnable> viewerRunner,
            TabLabels labels
    ) {
        if (player == null || tabs == null || tabs.isEmpty()) {
            return;
        }
        String effectiveInitial = initialTabId;
        Map<String, Supplier<? extends Pane>> factories = new LinkedHashMap<>();
        for (TabSection section : tabs) {
            if (effectiveInitial == null || effectiveInitial.isBlank()) {
                effectiveInitial = section.id();
            }
            factories.put(section.id(), () -> buildTabContentPane(
                    section, skinService, asyncExecutor, viewerRunner, labels
            ));
        }
        if (!factories.containsKey(effectiveInitial)) {
            effectiveInitial = tabs.getFirst().id();
        }
        Tab<String> tab = SparrowWindows.lazyTabs(factories, effectiveInitial);

        ItemStack bgGlass = GuiItems.filler(Material.GRAY_STAINED_GLASS_PANE);
        Pane.Builder<NormalPane, ?> root = Pane.builder(
                "012345678",
                "TTTTTTTTT",
                "TTTTTTTTT",
                "TTTTTTTTT",
                "TTTTTTTTT",
                "####B####"
        ).setBackground(ItemProvider.constant(bgGlass));
        root.addIngredient('T', tab);
        for (int i = 0; i < Math.min(9, tabs.size()); i++) {
            TabSection sec = tabs.get(i);
            char sym = (char) ('0' + i);
            ItemBuilder btn = Item.builder()
                    .dependsOn(tab.selected())
                    .addClickGuard(ItemGuards.throttle(100L))
                    .setItemProvider(ctx -> {
                        boolean selected = sec.id().equals(tab.selected().get());
                        return GuiItems.button(sec.tabMaterial(), sec.tabName(), sec.tabLore(), selected || sec.tabGlow());
                    })
                    .addClickHandler(click -> tab.select(sec.id()));
            root.addIngredient(sym, btn.build());
        }
        root.addIngredient('B', Item.builder()
                .addClickGuard(ItemGuards.throttle(100L))
                .setItemProviderConstant(GuiItems.button(Material.ARROW, labels.navBack()))
                .addClickHandler(click -> {
                    if (onBack != null) {
                        onBack.run();
                    } else {
                        click.window().backOrClose();
                    }
                }).build());

        NormalWindow.builder()
                .setTitle(title)
                .setUpperPane(root.build())
                .setSessionKind(WindowSession.Kind.RETAINED_STACK)
                .addModifier(w -> w.offhandFrozen(true))
                .open(player);
    }

    private static Pane buildTabContentPane(
            TabSection section,
            @Nullable SkinService skinService,
            Executor asyncExecutor,
            Consumer<Runnable> viewerRunner,
            TabLabels labels
    ) {
        ItemStack bg = GuiItems.filler(Material.BLACK_STAINED_GLASS_PANE);
        if (section.asyncPageFetcher() != null && section.asyncTotalCount() != null) {
            int pageSize = 27;
            Page<TabItem> page = Page.async(
                    asyncExecutor,
                    pageIndex -> section.asyncPageFetcher().apply(pageIndex, pageSize).join(),
                    () -> {
                        Integer c = section.asyncTotalCount().get();
                        return c != null ? Math.max(0, c) : 0;
                    }
            );
            if (page.count().get() > 1) {
                page.prefetch(1);
            }
            Pane.Builder<NormalPane, ?> pane = Pane.builder(
                    "CCCCCCCCC",
                    "CCCCCCCCC",
                    "CCCCCCCCC",
                    "###<#>###"
            ).setBackground(ItemProvider.constant(bg));
            pane.addIngredient('C', page, item -> Element.item(buildTabItem(item, skinService, viewerRunner, labels)));
            pane.addIngredient('<', Item.builder()
                    .dependsOn(page.page(), page.count())
                    .addClickGuard(ItemGuards.throttle(100L))
                    .setItemProvider(ctx -> GuiItems.button(Material.ARROW,
                            labels.navPrevPage().apply(page.page().get() + 1, Math.max(1, page.count().get()))))
                    .addClickHandler(click -> {
                        if (page.page().get() > 0) page.advance(-1);
                    }).build());
            pane.addIngredient('>', Item.builder()
                    .dependsOn(page.page(), page.count())
                    .addClickGuard(ItemGuards.throttle(100L))
                    .setItemProvider(ctx -> GuiItems.button(Material.ARROW,
                            labels.navNextPage().apply(page.page().get() + 1, Math.max(1, page.count().get()))))
                    .addClickHandler(click -> {
                        int cur = page.page().get();
                        int total = Math.max(1, page.count().get());
                        if (cur + 1 < total) {
                            page.advance(1);
                            if (cur + 2 < total) page.prefetch(cur + 2);
                        }
                    }).build());
            return pane.build();
        }
        List<TabItem> items = section.contentSupplier() != null ? section.contentSupplier().get() : List.of();
        int pageSize = 27;
        Page<TabItem> page = Page.of(items != null ? items : List.of(), pageSize);
        Pane.Builder<NormalPane, ?> pane = Pane.builder(
                "CCCCCCCCC",
                "CCCCCCCCC",
                "CCCCCCCCC",
                "###<#>###"
        ).setBackground(ItemProvider.constant(bg));
        pane.addIngredient('C', page, item -> Element.item(buildTabItem(item, skinService, viewerRunner, labels)));
        pane.addIngredient('<', Item.builder()
                .dependsOn(page.page(), page.count())
                .addClickGuard(ItemGuards.throttle(100L))
                .setItemProvider(ctx -> page.page().get() > 0
                        ? GuiItems.button(Material.ARROW, labels.navPrevShort())
                        : bg)
                .addClickHandler(click -> {
                    if (page.page().get() > 0) page.advance(-1);
                }).build());
        pane.addIngredient('>', Item.builder()
                .dependsOn(page.page(), page.count())
                .addClickGuard(ItemGuards.throttle(100L))
                .setItemProvider(ctx -> page.page().get() + 1 < Math.max(1, page.count().get())
                        ? GuiItems.button(Material.ARROW, labels.navNextShort())
                        : bg)
                .addClickHandler(click -> {
                    if (page.page().get() + 1 < Math.max(1, page.count().get())) page.advance(1);
                }).build());
        return pane.build();
    }

    private static Item buildTabItem(
            TabItem tabItem,
            @Nullable SkinService skinService,
            Consumer<Runnable> viewerRunner,
            TabLabels labels
    ) {
        ItemBuilder builder;
        if (tabItem.material() == Material.PLAYER_HEAD && tabItem.skullOwnerId() != null) {
            builder = SparrowWindows.asyncSkinHeadBuilder(
                    skinService,
                    tabItem.skullOwnerId(),
                    tabItem.skullOwnerName() != null ? tabItem.skullOwnerName() : "Player",
                    tabItem.name() != null ? tabItem.name() : Component.translatable("entity.minecraft.player"),
                    tabItem.lore()
            );
        } else {
            ItemStack rendered = GuiItems.button(tabItem.material(), tabItem.name(), tabItem.lore(), tabItem.glow());
            builder = Item.builder().setItemProvider(ctx -> {
                ctx.remember(tabItem);
                return rendered;
            });
        }
        if (tabItem.guardedAsyncClick() != null) {
            builder.addClickGuard(ItemGuards.throttle(150L));
            builder.addClickHandler(click -> {
                Window w = click.window();
                int slot = click.windowSlot();
                if (w.frozenAt(slot)) return;
                var prev = w.visualizerProvider(slot);
                ItemStack working = GuiItems.button(Material.CLOCK, labels.processing(), List.of(), false);
                w.frozenAt(slot, true);
                w.setVisualizerItem(slot, raw -> working);
                tabItem.guardedAsyncClick().get().whenComplete((ok, ex) -> viewerRunner.accept(() -> {
                    w.setVisualizerProvider(slot, prev);
                    w.frozenAt(slot, false);
                    w.notifyUpdate(slot);
                    if (ex == null && Boolean.TRUE.equals(ok)) {
                        SparrowWindows.playSuccessRipple(w, new int[]{slot});
                    }
                }));
            });
        } else if (tabItem.onClick() != null) {
            builder.addClickGuard(ItemGuards.throttle(100L));
            builder.addClickHandler(click -> tabItem.onClick().run());
        }
        return builder.build();
    }

    public static void openCartographyPreview(
            Player player,
            Component title,
            byte @Nullable [] mapPixels,
            Component infoLabel,
            Component zoomLabel,
            @Nullable Runnable onZoomToggle
    ) {
        if (player == null) return;
        Pane inputPane = Pane.builder("M", "Z")
                .addIngredient('M', Item.simple(GuiItems.button(Material.FILLED_MAP, infoLabel)))
                .addIngredient('Z', Item.builder()
                        .addClickGuard(ItemGuards.throttle(150L))
                        .setItemProviderConstant(GuiItems.button(Material.SPYGLASS, zoomLabel))
                        .addClickHandler(click -> {
                            if (onZoomToggle != null) onZoomToggle.run();
                        }).build())
                .build();
        Pane resultPane = Pane.single(Item.simple(GuiItems.button(Material.COMPASS, infoLabel)));
        var builder = SparrowWindows.cartography(title, inputPane, resultPane, null);
        if (mapPixels != null && mapPixels.length == 128 * 128) {
            builder.setMap(mapPixels);
        }
        builder.open(player);
    }

    public static void openFurnaceProgress(
            Player player,
            Component title,
            double cookProgress,
            double fuelProgress,
            ItemStack input,
            ItemStack fuel,
            ItemStack result
    ) {
        if (player == null) return;
        Pane inputPane = Pane.single(Item.simple(input));
        Pane fuelPane = Pane.single(Item.simple(fuel));
        Pane resultPane = Pane.single(Item.simple(result));
        SparrowWindows.furnace(title, inputPane, fuelPane, resultPane, cookProgress, fuelProgress).open(player);
    }

    public static void playSuccessRipple(@Nullable GuiWindow window, int... slots) {
        if (window != null) {
            window.playSuccessRipple(slots);
        }
    }
}
