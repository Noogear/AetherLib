package com.aether.gui.menu;

import com.aether.gui.item.GuiItemSpec;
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
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;

/**
 * Reusable YAML-driven paginated menu builder supporting static lists, reactive {@link Signal}
 * lists, and non-blocking {@link Page#async} IO pagination with automatic next-page prefetch,
 * window open/close events, and extra declarative icons.
 */
public final class PaginatedMenuBuilder {

    private static final int DEFAULT_PAGE_SIZE = 28;
    private static final long NAV_THROTTLE_MS = 120L;
    private static final Material DEFAULT_FILLER = Material.GRAY_STAINED_GLASS_PANE;
    private static final Set<Character> BUILTIN_SYMBOLS = Set.of('#', '.', '<', '>', 'B', 'L', 'R', '=');

    private PaginatedMenuBuilder() {
    }

    public static void openMenu(
            Player player,
            String menuId,
            Component title,
            List<Item> entries,
            @Nullable Item topExtraLeft,
            @Nullable Item topExtraRight,
            @Nullable Runnable onBack,
            MenuRegistry registry,
            @Nullable MenuSession session,
            Component backLabel,
            Component closeLabel
    ) {
        MenuSpec spec = registry != null ? registry.menuSpec(menuId) : null;
        open(player, title, entries, topExtraLeft, topExtraRight, onBack, spec,
                session != null ? session : MenuSession.EMPTY, registry, backLabel, closeLabel);
    }

    public static void open(
            Player player,
            Component title,
            List<Item> entries,
            @Nullable Item topExtraLeft,
            @Nullable Item topExtraRight,
            @Nullable Runnable onBack,
            @Nullable MenuSpec menuSpec,
            @Nullable MenuSession session,
            @Nullable MenuRegistry registry,
            Component backLabel,
            Component closeLabel
    ) {
        List<String> layoutRows = resolveRows(menuSpec, topExtraRight != null);
        int pageSize = resolvePageSize(menuSpec, layoutRows);
        Page<Item> page = Page.of(entries, pageSize);
        openWithPage(player, title, page, false, topExtraLeft, topExtraRight, onBack, menuSpec, session, registry, layoutRows, backLabel, closeLabel);
    }

    public static void openReactive(
            Player player,
            Component title,
            Signal<? extends List<? extends Item>> entriesSignal,
            @Nullable Item topExtraLeft,
            @Nullable Item topExtraRight,
            @Nullable Runnable onBack,
            @Nullable MenuSpec menuSpec,
            @Nullable MenuSession session,
            @Nullable MenuRegistry registry,
            Component backLabel,
            Component closeLabel
    ) {
        List<String> layoutRows = resolveRows(menuSpec, topExtraRight != null);
        int pageSize = resolvePageSize(menuSpec, layoutRows);
        Page<Item> page = Page.of(entriesSignal, pageSize);
        openWithPage(player, title, page, false, topExtraLeft, topExtraRight, onBack, menuSpec, session, registry, layoutRows, backLabel, closeLabel);
    }

    public static void openAsync(
            Player player,
            Component title,
            Executor ioExecutor,
            IntFunction<? extends List<Item>> pageFetcher,
            IntSupplier totalPagesSupplier,
            @Nullable Item topExtraLeft,
            @Nullable Item topExtraRight,
            @Nullable Runnable onBack,
            @Nullable MenuSpec menuSpec,
            @Nullable MenuSession session,
            @Nullable MenuRegistry registry,
            Component backLabel,
            Component closeLabel
    ) {
        List<String> layoutRows = resolveRows(menuSpec, topExtraRight != null);
        Page<Item> page = Page.async(ioExecutor, pageFetcher, totalPagesSupplier);
        openWithPage(player, title, page, true, topExtraLeft, topExtraRight, onBack, menuSpec, session, registry, layoutRows, backLabel, closeLabel);
    }

    private static void openWithPage(
            Player player,
            Component title,
            Page<Item> page,
            boolean prefetchNext,
            @Nullable Item topExtraLeft,
            @Nullable Item topExtraRight,
            @Nullable Runnable onBack,
            @Nullable MenuSpec menuSpec,
            @Nullable MenuSession session,
            @Nullable MenuRegistry registry,
            List<String> layoutRows,
            Component backLabel,
            Component closeLabel
    ) {
        GuiItemSpec primaryFillerCfg = displayOf(menuSpec, '#');
        Item border = Item.simple(GuiItems.fromSpec(
                primaryFillerCfg, DEFAULT_FILLER, Component.text(" "), List.of(), false, null
        ));

        GuiItemSpec prevCfg = displayOf(menuSpec, '<');
        GuiItemSpec nextCfg = displayOf(menuSpec, '>');
        GuiItemSpec backCfg = displayOf(menuSpec, 'B');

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
                    if (page.page().get() <= 0) return;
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
                    if (curIdx + 1 >= total) return;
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
            GuiItemSpec secCfg = displayOf(menuSpec, '=');
            pane.addIngredient('=', Item.simple(GuiItems.fromSpec(secCfg, DEFAULT_FILLER, Component.text(" "), List.of(), false, null)));
        }

        if (menuSpec != null) {
            MenuAction.populateExtraIcons(pane, menuSpec, BUILTIN_SYMBOLS, session, registry);
        }

        if (prefetchNext && page.count().get() > 1) {
            page.prefetch(1);
        }

        Window.Builder<?, ?> windowBuilder = Window.builder(pane.build())
                .setTitle(title);
        if (session != null) {
            windowBuilder.setData(session);
        }
        if (menuSpec != null) {
            windowBuilder.setBackOnPlayerClose(menuSpec.backOnClose());
            MenuAction.applyWindowEvents(windowBuilder, menuSpec, player, session, registry);
        }
        windowBuilder.open(player);
    }

    private static @Nullable GuiItemSpec displayOf(@Nullable MenuSpec spec, char symbol) {
        if (spec == null) return null;
        MenuIconSpec icon = spec.icon(symbol);
        return icon != null ? icon.display() : null;
    }

    private static List<String> resolveRows(@Nullable MenuSpec spec, boolean hasTopRight) {
        if (spec != null && !spec.layout().isEmpty()) {
            return spec.layout();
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

    private static int resolvePageSize(@Nullable MenuSpec spec, List<String> rows) {
        if (spec != null && !spec.layout().isEmpty()) {
            int count = spec.countSymbol('.');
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
            if (row != null && row.indexOf(symbol) >= 0) return true;
        }
        return false;
    }
}
