package com.aether.gui.sparrow;

import com.aether.gui.config.GuiItemSpec;
import com.aether.gui.config.GuiLayoutConfig;
import com.aether.gui.item.GuiItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;

/**
 * Reusable YAML-driven paginated chest menu builder backed by Sparrow-UI {@link Page},
 * supporting:
 * <ul>
 *   <li>Static list pagination ({@link #open})</li>
 *   <li>Reactive {@link Signal}-driven live pagination ({@link #openReactive})</li>
 *   <li>Non-blocking {@link Page#async} IO pagination with automatic next-page {@link Page#prefetch(int)} ({@link #openAsync})</li>
 *   <li>Built-in navigation click throttling ({@link ItemGuards#throttle(long)}) and {@code dependsOn} partial re-renders</li>
 * </ul>
 */
public final class PaginatedGuiBuilder {

    private static final int DEFAULT_PAGE_SIZE = 28;
    private static final long NAV_THROTTLE_MS = 120L;

    private PaginatedGuiBuilder() {
    }

    public static void open(
            Player player,
            Component title,
            List<Item> entries,
            @Nullable Item topExtraLeft,
            @Nullable Item topExtraRight,
            @Nullable Runnable onBack,
            @Nullable GuiLayoutConfig layoutConfig,
            Material fillerMaterial,
            Component backLabel,
            Component closeLabel
    ) {
        List<String> layoutRows = resolveRows(layoutConfig, topExtraRight != null);
        int pageSize = resolvePageSize(layoutConfig, layoutRows);
        Page<Item> page = Page.of(entries, pageSize);
        openWithPage(player, title, page, false, topExtraLeft, topExtraRight, onBack, layoutConfig, layoutRows, fillerMaterial, backLabel, closeLabel);
    }

    /**
     * Opens a reactive paginated menu backed by a Sparrow-UI {@link Signal} of items;
     * updates to the signal automatically re-render only modified slots.
     */
    public static void openReactive(
            Player player,
            Component title,
            Signal<? extends List<? extends Item>> entriesSignal,
            @Nullable Item topExtraLeft,
            @Nullable Item topExtraRight,
            @Nullable Runnable onBack,
            @Nullable GuiLayoutConfig layoutConfig,
            Material fillerMaterial,
            Component backLabel,
            Component closeLabel
    ) {
        List<String> layoutRows = resolveRows(layoutConfig, topExtraRight != null);
        int pageSize = resolvePageSize(layoutConfig, layoutRows);
        Page<Item> page = Page.of(entriesSignal, pageSize);
        openWithPage(player, title, page, false, topExtraLeft, topExtraRight, onBack, layoutConfig, layoutRows, fillerMaterial, backLabel, closeLabel);
    }

    /**
     * Opens an asynchronous paginated menu backed by {@link Page#async} for database or IO queries,
     * with automatic lookahead prefetching ({@link Page#prefetch(int)}) of the next page.
     *
     * @param ioExecutor         off-thread executor (e.g. {@code BackgroundIoExecutor})
     * @param pageFetcher        zero-based page index &rarr; items for that page
     * @param totalPagesSupplier total page count supplier (&ge; 1)
     */
    public static void openAsync(
            Player player,
            Component title,
            Executor ioExecutor,
            IntFunction<? extends List<Item>> pageFetcher,
            IntSupplier totalPagesSupplier,
            @Nullable Item topExtraLeft,
            @Nullable Item topExtraRight,
            @Nullable Runnable onBack,
            @Nullable GuiLayoutConfig layoutConfig,
            Material fillerMaterial,
            Component backLabel,
            Component closeLabel
    ) {
        List<String> layoutRows = resolveRows(layoutConfig, topExtraRight != null);
        Page<Item> page = Page.async(ioExecutor, pageFetcher, totalPagesSupplier);
        openWithPage(player, title, page, true, topExtraLeft, topExtraRight, onBack, layoutConfig, layoutRows, fillerMaterial, backLabel, closeLabel);
    }

    private static void openWithPage(
            Player player,
            Component title,
            Page<Item> page,
            boolean prefetchNext,
            @Nullable Item topExtraLeft,
            @Nullable Item topExtraRight,
            @Nullable Runnable onBack,
            @Nullable GuiLayoutConfig layoutConfig,
            List<String> layoutRows,
            Material fillerMaterial,
            Component backLabel,
            Component closeLabel
    ) {
        GuiItemSpec primaryFillerCfg = layoutConfig != null ? layoutConfig.item('#') : null;
        Material resolvedFiller = fillerMaterial != null ? fillerMaterial : Material.GRAY_STAINED_GLASS_PANE;
        Item border = Item.simple(GuiItems.fromSpec(
                primaryFillerCfg, resolvedFiller, Component.text(" "), List.of(), false, null
        ));

        GuiItemSpec prevCfg = layoutConfig != null ? layoutConfig.item('<') : null;
        GuiItemSpec nextCfg = layoutConfig != null ? layoutConfig.item('>') : null;
        GuiItemSpec backCfg = layoutConfig != null ? layoutConfig.item('B') : null;

        Item prevBtn = Item.builder()
                .setItemProvider(ctx -> {
                    int cur = page.page().get() + 1;
                    int total = Math.max(1, page.count().get());
                    return GuiItems.fromSpec(
                            prevCfg,
                            cur > 1 ? Material.ARROW : Material.GRAY_DYE,
                            GuiItems.plain("<< " + cur + "/" + total, cur > 1 ? NamedTextColor.YELLOW : NamedTextColor.DARK_GRAY),
                            List.of(),
                            false,
                            null,
                            Placeholder.unparsed("current", String.valueOf(cur)),
                            Placeholder.unparsed("total", String.valueOf(total))
                    );
                })
                .dependsOn(page.page(), page.count())
                .addClickGuard(ItemGuards.throttle(NAV_THROTTLE_MS))
                .addClickHandler(click -> {
                    if (page.page().get() <= 0) {
                        return;
                    }
                    GuiItems.playClickSound(click.player(), prevCfg);
                    page.advance(-1);
                })
                .build();

        Item nextBtn = Item.builder()
                .setItemProvider(ctx -> {
                    int cur = page.page().get() + 1;
                    int total = Math.max(1, page.count().get());
                    return GuiItems.fromSpec(
                            nextCfg,
                            cur < total ? Material.ARROW : Material.GRAY_DYE,
                            GuiItems.plain(cur + "/" + total + " >>", cur < total ? NamedTextColor.YELLOW : NamedTextColor.DARK_GRAY),
                            List.of(),
                            false,
                            null,
                            Placeholder.unparsed("current", String.valueOf(cur)),
                            Placeholder.unparsed("total", String.valueOf(total))
                    );
                })
                .dependsOn(page.page(), page.count())
                .addClickGuard(ItemGuards.throttle(NAV_THROTTLE_MS))
                .addClickHandler(click -> {
                    int curIdx = page.page().get();
                    int total = Math.max(1, page.count().get());
                    if (curIdx + 1 >= total) {
                        return;
                    }
                    GuiItems.playClickSound(click.player(), nextCfg);
                    page.advance(1);
                    if (prefetchNext && curIdx + 2 < total) {
                        page.prefetch(curIdx + 2);
                    }
                })
                .build();

        Item backOrCloseBtn = Item.builder()
                .setItemProviderConstant(GuiItems.fromSpec(
                        backCfg,
                        onBack != null ? Material.BARRIER : Material.OAK_DOOR,
                        onBack != null ? backLabel : closeLabel,
                        List.of(),
                        false,
                        null
                ))
                .addClickGuard(ItemGuards.throttle(NAV_THROTTLE_MS))
                .addClickHandler(click -> {
                    GuiItems.playClickSound(click.player(), backCfg);
                    if (onBack != null) {
                        onBack.run();
                    } else {
                        click.window().close();
                    }
                })
                .build();

        Pane.Builder<NormalPane, ?> pane = Pane.builder(layoutRows.toArray(String[]::new))
                .addIngredient('#', border)
                .addIngredient('.', page)
                .addIngredient('<', prevBtn)
                .addIngredient('>', nextBtn)
                .addIngredient('B', backOrCloseBtn);

        if (containsSymbol(layoutRows, 'L')) {
            pane.addIngredient('L', topExtraLeft != null ? topExtraLeft : border);
        }
        if (containsSymbol(layoutRows, 'R')) {
            pane.addIngredient('R', topExtraRight != null ? topExtraRight : border);
        }
        if (containsSymbol(layoutRows, '=')) {
            GuiItemSpec secCfg = layoutConfig != null ? layoutConfig.item('=') : null;
            pane.addIngredient('=', Item.simple(GuiItems.fromSpec(secCfg, resolvedFiller, Component.text(" "), List.of(), false, null)));
        }

        if (prefetchNext && page.count().get() > 1) {
            page.prefetch(1);
        }

        Window.builder(pane.build())
                .setTitle(title)
                .open(player);
    }

    private static List<String> resolveRows(@Nullable GuiLayoutConfig cfg, boolean hasTopRight) {
        if (cfg != null && !cfg.layout().isEmpty()) {
            return cfg.layout();
        }
        return List.of(
                hasTopRight ? "L#######R" : "L########",
                "#.......#",
                "#.......#",
                "#.......#",
                "#.......#",
                "###<B>###"
        );
    }

    private static int resolvePageSize(@Nullable GuiLayoutConfig cfg, List<String> rows) {
        if (cfg != null && !cfg.layout().isEmpty()) {
            int count = cfg.countSymbol('.');
            return count > 0 ? count : DEFAULT_PAGE_SIZE;
        }
        int count = 0;
        for (String row : rows) {
            for (int i = 0; i < row.length(); i++) {
                if (row.charAt(i) == '.') count++;
            }
        }
        return count > 0 ? count : DEFAULT_PAGE_SIZE;
    }

    private static boolean containsSymbol(List<String> rows, char symbol) {
        for (String row : rows) {
            if (row != null && row.indexOf(symbol) >= 0) {
                return true;
            }
        }
        return false;
    }
}
