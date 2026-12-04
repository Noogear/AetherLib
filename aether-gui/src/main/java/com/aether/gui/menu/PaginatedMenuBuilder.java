package com.aether.gui.menu;

import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.ItemBuilder;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.pane.Element;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.Structure;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.NormalWindow;
import net.momirealms.sparrow.ui.window.Window;
import net.momirealms.sparrow.ui.window.WindowSession;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;

/**
 * Reusable YAML-driven paginated menu builder supporting static lists, reactive {@link Signal}
 * lists, pre-built {@link Page}s, and non-blocking {@link Page#async} IO pagination with cached
 * {@link Structure}s, tree navigation ({@code parent}), {@code initialPage}, optional disabled-nav
 * border replacement, custom symbol ingredients, YAML nav actions, and both
 * {@code {current}/{total}} &amp; {@code {page}/{total_pages}} placeholders.
 */
public final class PaginatedMenuBuilder {

    private static final int DEFAULT_PAGE_SIZE = 28;
    private static final long NAV_THROTTLE_MS = 120L;
    private static final Material DEFAULT_FILLER = Material.GRAY_STAINED_GLASS_PANE;
    private static final Set<Character> BUILTIN_SYMBOLS = Set.of('#', '.', '<', '>', 'B', 'L', 'R', '=');
    private static final GuiSharedCache FALLBACK_CACHE = new GuiSharedCache();

    private PaginatedMenuBuilder() {
    }

    public static Builder builder() {
        return new Builder();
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
        builder()
                .title(title)
                .entries(entries)
                .topExtraLeft(topExtraLeft)
                .topExtraRight(topExtraRight)
                .onBack(onBack)
                .menuSpec(menuSpec)
                .session(session)
                .registry(registry)
                .backLabel(backLabel)
                .closeLabel(closeLabel)
                .open(player);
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
        builder()
                .title(title)
                .reactiveEntries(entriesSignal)
                .topExtraLeft(topExtraLeft)
                .topExtraRight(topExtraRight)
                .onBack(onBack)
                .menuSpec(menuSpec)
                .session(session)
                .registry(registry)
                .backLabel(backLabel)
                .closeLabel(closeLabel)
                .open(player);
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
        builder()
                .title(title)
                .asyncEntries(ioExecutor, pageFetcher, totalPagesSupplier)
                .topExtraLeft(topExtraLeft)
                .topExtraRight(topExtraRight)
                .onBack(onBack)
                .menuSpec(menuSpec)
                .session(session)
                .registry(registry)
                .backLabel(backLabel)
                .closeLabel(closeLabel)
                .open(player);
    }

    public static final class Builder {

        private @Nullable Window parent;
        private Component title = Component.empty();
        private @Nullable List<Item> staticEntries;
        private @Nullable Signal<? extends List<? extends Item>> reactiveEntries;
        private @Nullable Page<? extends Item> customPage;
        private @Nullable Page<?> mappedPage;
        private @Nullable Function<Object, ? extends Element> pageMapper;
        private @Nullable Executor asyncExecutor;
        private @Nullable IntFunction<? extends List<Item>> asyncFetcher;
        private @Nullable IntSupplier asyncTotalSupplier;
        private boolean prefetchNext;
        private int initialPage;
        private boolean hideDisabledNav;
        private @Nullable Item topExtraLeft;
        private @Nullable Item topExtraRight;
        private @Nullable Runnable onBack;
        private @Nullable MenuSpec menuSpec;
        private @Nullable MenuSession session;
        private @Nullable MenuRegistry registry;
        private @Nullable GuiSharedCache sharedCache;
        private Material defaultFiller = DEFAULT_FILLER;
        private @Nullable List<String> fallbackRows;
        private Component backLabel = GuiItems.plain("Back", NamedTextColor.YELLOW);
        private Component closeLabel = GuiItems.plain("Close", NamedTextColor.RED);
        private boolean customBackLabel;
        private boolean customCloseLabel;
        private @Nullable Consumer<NormalWindow.Builder> windowCustomizer;
        private final Map<Character, Item> customItems = new LinkedHashMap<>();
        private final Map<Character, ItemBuilder> customBuilders = new LinkedHashMap<>();

        private Builder() {
        }

        public Builder parent(@Nullable Window parent) {
            this.parent = parent;
            return this;
        }

        public Builder title(Component title) {
            this.title = Objects.requireNonNull(title, "title");
            return this;
        }

        public Builder entries(List<Item> entries) {
            this.staticEntries = entries != null ? entries : List.of();
            this.reactiveEntries = null;
            this.customPage = null;
            this.mappedPage = null;
            this.pageMapper = null;
            this.asyncExecutor = null;
            this.prefetchNext = false;
            return this;
        }

        public Builder reactiveEntries(Signal<? extends List<? extends Item>> signal) {
            this.reactiveEntries = Objects.requireNonNull(signal, "signal");
            this.staticEntries = null;
            this.customPage = null;
            this.mappedPage = null;
            this.pageMapper = null;
            this.asyncExecutor = null;
            this.prefetchNext = false;
            return this;
        }

        public Builder page(Page<? extends Item> page, boolean prefetchNext) {
            this.customPage = Objects.requireNonNull(page, "page");
            this.mappedPage = null;
            this.pageMapper = null;
            this.staticEntries = null;
            this.reactiveEntries = null;
            this.asyncExecutor = null;
            this.prefetchNext = prefetchNext;
            return this;
        }

        @SuppressWarnings("unchecked")
        public <T> Builder page(Page<T> page, Function<? super T, ? extends Element> mapper, boolean prefetchNext) {
            this.mappedPage = Objects.requireNonNull(page, "page");
            this.pageMapper = (Function<Object, ? extends Element>) Objects.requireNonNull(mapper, "mapper");
            this.customPage = null;
            this.staticEntries = null;
            this.reactiveEntries = null;
            this.asyncExecutor = null;
            this.prefetchNext = prefetchNext;
            return this;
        }

        public Builder asyncEntries(
                Executor ioExecutor,
                IntFunction<? extends List<Item>> pageFetcher,
                IntSupplier totalPagesSupplier
        ) {
            this.asyncExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
            this.asyncFetcher = Objects.requireNonNull(pageFetcher, "pageFetcher");
            this.asyncTotalSupplier = Objects.requireNonNull(totalPagesSupplier, "totalPagesSupplier");
            this.staticEntries = null;
            this.reactiveEntries = null;
            this.customPage = null;
            this.mappedPage = null;
            this.pageMapper = null;
            this.prefetchNext = true;
            return this;
        }

        public Builder initialPage(int initialPage) {
            this.initialPage = Math.max(0, initialPage);
            return this;
        }

        public Builder hideDisabledNav(boolean hideDisabledNav) {
            this.hideDisabledNav = hideDisabledNav;
            return this;
        }

        public Builder topExtraLeft(@Nullable Item item) {
            this.topExtraLeft = item;
            return this;
        }

        public Builder topExtraRight(@Nullable Item item) {
            this.topExtraRight = item;
            return this;
        }

        public Builder onBack(@Nullable Runnable onBack) {
            this.onBack = onBack;
            return this;
        }

        public Builder menuSpec(@Nullable MenuSpec menuSpec) {
            this.menuSpec = menuSpec;
            return this;
        }

        public Builder session(@Nullable MenuSession session) {
            this.session = session;
            return this;
        }

        public Builder registry(@Nullable MenuRegistry registry) {
            this.registry = registry;
            return this;
        }

        public Builder sharedCache(@Nullable GuiSharedCache sharedCache) {
            this.sharedCache = sharedCache;
            return this;
        }

        public Builder defaultFiller(Material defaultFiller) {
            this.defaultFiller = defaultFiller != null ? defaultFiller : DEFAULT_FILLER;
            return this;
        }

        public Builder fallbackRows(List<String> fallbackRows) {
            this.fallbackRows = fallbackRows;
            return this;
        }

        public Builder backLabel(Component backLabel) {
            this.backLabel = backLabel;
            this.customBackLabel = true;
            return this;
        }

        public Builder closeLabel(Component closeLabel) {
            this.closeLabel = closeLabel;
            this.customCloseLabel = true;
            return this;
        }

        public Builder windowCustomizer(@Nullable Consumer<NormalWindow.Builder> customizer) {
            this.windowCustomizer = customizer;
            return this;
        }

        public Builder ingredient(char symbol, Item item) {
            this.customItems.put(symbol, Objects.requireNonNull(item, "item"));
            this.customBuilders.remove(symbol);
            return this;
        }

        public Builder ingredient(char symbol, ItemBuilder builder) {
            this.customBuilders.put(symbol, Objects.requireNonNull(builder, "builder"));
            this.customItems.remove(symbol);
            return this;
        }

        public void open(Player player) {
            List<String> layoutRows = resolveRows(menuSpec, fallbackRows, topExtraRight != null);
            int pageSize = resolvePageSize(menuSpec, layoutRows);
            Page<?> page;
            Page<? extends Item> itemPage = null;
            if (mappedPage != null) {
                page = mappedPage;
            } else if (customPage != null) {
                itemPage = customPage;
                page = customPage;
            } else if (asyncExecutor != null && asyncFetcher != null && asyncTotalSupplier != null) {
                itemPage = Page.async(asyncExecutor, asyncFetcher, asyncTotalSupplier);
                page = itemPage;
            } else if (reactiveEntries != null) {
                itemPage = Page.of(reactiveEntries, pageSize);
                page = itemPage;
            } else {
                itemPage = Page.of(staticEntries != null ? staticEntries : List.of(), pageSize);
                page = itemPage;
            }

            int totalCount = Math.max(1, page.count().get());
            if (initialPage > 0) {
                page.setPage(Math.min(initialPage, totalCount - 1));
            }

            GuiSharedCache cache = sharedCache != null
                    ? sharedCache
                    : (registry != null ? registry.sharedCache() : FALLBACK_CACHE);
            long throttleMs = menuSpec != null ? menuSpec.clickThrottleMs(NAV_THROTTLE_MS) : NAV_THROTTLE_MS;

            GuiItemSpec primaryFillerCfg = displayOf(menuSpec, '#');
            ItemStack borderStack = GuiItems.fromSpec(
                    primaryFillerCfg, defaultFiller, Component.text(" "), List.of(), false, null
            );
            Item border = (primaryFillerCfg != null && MenuIconSpec.isDisplayStatic(primaryFillerCfg))
                    ? cache.staticItem(primaryFillerCfg, defaultFiller)
                    : Item.simple(borderStack);
            if (border == null) {
                border = Item.simple(borderStack);
            }

            MenuIconSpec prevIcon = menuSpec != null ? menuSpec.icon('<') : null;
            MenuIconSpec nextIcon = menuSpec != null ? menuSpec.icon('>') : null;
            MenuIconSpec backIcon = menuSpec != null ? menuSpec.icon('B') : null;
            GuiItemSpec prevCfg = prevIcon != null ? prevIcon.display() : null;
            GuiItemSpec nextCfg = nextIcon != null ? nextIcon.display() : null;
            GuiItemSpec backCfg = backIcon != null ? backIcon.display() : null;
            MenuSession effectiveSession = session != null ? session : MenuSession.EMPTY;

            Item prevBtn = Item.builder()
                    .setItemProvider(ctx -> {
                        int cur = page.page().get() + 1;
                        int total = Math.max(1, page.count().get());
                        if (hideDisabledNav && cur <= 1) {
                            return borderStack;
                        }
                        String curStr = String.valueOf(cur);
                        String totalStr = String.valueOf(total);
                        Component fallbackPrev = navFallbackLabel(
                                registry, player, "gui.prev-page",
                                GuiItems.plain("<< " + curStr + "/" + totalStr, cur > 1 ? NamedTextColor.YELLOW : NamedTextColor.DARK_GRAY),
                                curStr, totalStr
                        );
                        return GuiItems.fromSpec(
                                prevCfg,
                                cur > 1 ? Material.ARROW : Material.GRAY_DYE,
                                fallbackPrev,
                                List.of(),
                                false,
                                player,
                                Placeholder.unparsed("current", curStr),
                                Placeholder.unparsed("total", totalStr),
                                Placeholder.unparsed("page", curStr),
                                Placeholder.unparsed("total_pages", totalStr)
                        );
                    })
                    .dependsOn(page.page(), page.count())
                    .addClickGuard(ItemGuards.throttle(throttleMs))
                    .addClickHandler(click -> {
                        if (page.page().get() <= 0) return;
                        if (prevIcon != null && !prevIcon.actions().isEmpty()) {
                            playNavActions(prevIcon, click, effectiveSession, registry, () -> page.advance(-1));
                        } else {
                            GuiItems.playClickSound(click.player(), prevCfg);
                            page.advance(-1);
                        }
                    })
                    .build();

            Item nextBtn = Item.builder()
                    .setItemProvider(ctx -> {
                        int cur = page.page().get() + 1;
                        int total = Math.max(1, page.count().get());
                        if (hideDisabledNav && cur >= total) {
                            return borderStack;
                        }
                        String curStr = String.valueOf(cur);
                        String totalStr = String.valueOf(total);
                        Component fallbackNext = navFallbackLabel(
                                registry, player, "gui.next-page",
                                GuiItems.plain(curStr + "/" + totalStr + " >>", cur < total ? NamedTextColor.YELLOW : NamedTextColor.DARK_GRAY),
                                curStr, totalStr
                        );
                        return GuiItems.fromSpec(
                                nextCfg,
                                cur < total ? Material.ARROW : Material.GRAY_DYE,
                                fallbackNext,
                                List.of(),
                                false,
                                player,
                                Placeholder.unparsed("current", curStr),
                                Placeholder.unparsed("total", totalStr),
                                Placeholder.unparsed("page", curStr),
                                Placeholder.unparsed("total_pages", totalStr)
                        );
                    })
                    .dependsOn(page.page(), page.count())
                    .addClickGuard(ItemGuards.throttle(throttleMs))
                    .addClickHandler(click -> {
                        int curIdx = page.page().get();
                        int total = Math.max(1, page.count().get());
                        if (curIdx + 1 >= total) return;
                        Runnable advance = () -> {
                            page.advance(1);
                            if (prefetchNext && curIdx + 2 < total) {
                                page.prefetch(curIdx + 2);
                            }
                        };
                        if (nextIcon != null && !nextIcon.actions().isEmpty()) {
                            playNavActions(nextIcon, click, effectiveSession, registry, advance);
                        } else {
                            GuiItems.playClickSound(click.player(), nextCfg);
                            advance.run();
                        }
                    })
                    .build();

            Component effectiveBackLabel = backLabel;
            Component effectiveCloseLabel = closeLabel;
            if (registry != null && registry.messages() != null) {
                Locale viewerLocale = registry.resolveLocale(player);
                if (!customBackLabel && registry.messages().hasKey(viewerLocale, "gui.back")) {
                    effectiveBackLabel = registry.messages().render(viewerLocale, "gui.back");
                }
                if (!customCloseLabel && registry.messages().hasKey(viewerLocale, "gui.close")) {
                    effectiveCloseLabel = registry.messages().render(viewerLocale, "gui.close");
                }
            }

            Item backOrCloseBtn = Item.builder()
                    .setItemProviderConstant(GuiItems.fromSpec(
                            backCfg,
                            onBack != null || parent != null ? Material.BARRIER : Material.OAK_DOOR,
                            onBack != null || parent != null ? effectiveBackLabel : effectiveCloseLabel,
                            List.of(),
                            false,
                            player
                    ))
                    .addClickGuard(ItemGuards.throttle(throttleMs))
                    .addClickHandler(click -> {
                        if (backIcon != null && !backIcon.actions().isEmpty()) {
                            playBackActions(backIcon, click, effectiveSession, registry, onBack);
                        } else {
                            GuiItems.playClickSound(click.player(), backCfg);
                            if (onBack != null) {
                                onBack.run();
                            } else {
                                click.window().backOrClose();
                            }
                        }
                    })
                    .build();

            Structure structure = cache.structure(layoutRows);
            Pane.Builder<NormalPane, ?> pane = Pane.builder(structure);
            if (structure.contains("#")) {
                pane.addIngredient('#', border);
            }
            if (structure.contains(".")) {
                if (mappedPage != null && pageMapper != null) {
                    bindMappedPage(pane, mappedPage, pageMapper);
                } else if (itemPage != null) {
                    pane.addIngredient('.', itemPage);
                }
            }
            if (structure.contains("<")) {
                pane.addIngredient('<', prevBtn);
            }
            if (structure.contains(">")) {
                pane.addIngredient('>', nextBtn);
            }
            Set<Character> handled = new HashSet<>(BUILTIN_SYMBOLS);
            if (structure.contains("B") && !customItems.containsKey('B') && !customBuilders.containsKey('B')) {
                pane.addIngredient('B', backOrCloseBtn);
            }
            if (structure.contains("L") && !customItems.containsKey('L') && !customBuilders.containsKey('L')) {
                if (topExtraLeft != null) {
                    pane.addIngredient('L', topExtraLeft);
                } else if (menuSpec != null && menuSpec.icon('L') != null) {
                    handled.remove('L');
                } else {
                    pane.addIngredient('L', border);
                }
            }
            if (structure.contains("R") && !customItems.containsKey('R') && !customBuilders.containsKey('R')) {
                if (topExtraRight != null) {
                    pane.addIngredient('R', topExtraRight);
                } else if (menuSpec != null && menuSpec.icon('R') != null) {
                    handled.remove('R');
                } else {
                    pane.addIngredient('R', border);
                }
            }
            if (structure.contains("=") && !customItems.containsKey('=') && !customBuilders.containsKey('=')) {
                GuiItemSpec secCfg = displayOf(menuSpec, '=');
                pane.addIngredient('=', Item.simple(GuiItems.fromSpec(secCfg, defaultFiller, Component.text(" "), List.of(), false, null)));
            }

            for (Map.Entry<Character, Item> entry : customItems.entrySet()) {
                if (structure.contains(String.valueOf(entry.getKey()))) {
                    pane.addIngredient(entry.getKey(), entry.getValue());
                    handled.add(entry.getKey());
                }
            }
            for (Map.Entry<Character, ItemBuilder> entry : customBuilders.entrySet()) {
                if (structure.contains(String.valueOf(entry.getKey()))) {
                    pane.addIngredient(entry.getKey(), entry.getValue());
                    handled.add(entry.getKey());
                }
            }

            if (menuSpec != null) {
                MenuAction.populateExtraIcons(pane, menuSpec, handled, effectiveSession, registry);
            }

            if (prefetchNext && page.count().get() > 1) {
                page.prefetch(Math.min(page.page().get() + 1, page.count().get() - 1));
            }

            NormalWindow.Builder windowBuilder = NormalWindow.builder()
                    .setUpperPane(pane.build())
                    .setTitle(title)
                    .setSessionKind(WindowSession.Kind.TREE)
                    .setData(effectiveSession);
            if (menuSpec != null) {
                windowBuilder.setBackOnPlayerClose(menuSpec.backOnClose());
                MenuAction.applyWindowEvents(windowBuilder, menuSpec, player, effectiveSession, registry);
            }
            if (windowCustomizer != null) {
                windowCustomizer.accept(windowBuilder);
            }
            if (parent != null) {
                parent.navigate(windowBuilder);
            } else {
                windowBuilder.open(player);
            }
        }

        private static Component navFallbackLabel(
                @Nullable MenuRegistry registry,
                Player player,
                String langKey,
                Component defaultLabel,
                String curStr,
                String totalStr
        ) {
            if (registry != null && registry.messages() != null) {
                Locale loc = registry.resolveLocale(player);
                if (registry.messages().hasKey(loc, langKey)) {
                    return registry.messages().render(
                            loc,
                            langKey,
                            Placeholder.unparsed("current", curStr),
                            Placeholder.unparsed("total", totalStr),
                            Placeholder.unparsed("page", curStr),
                            Placeholder.unparsed("total_pages", totalStr)
                    );
                }
            }
            return defaultLabel;
        }

        @SuppressWarnings("unchecked")
        private static <T> void bindMappedPage(
                Pane.Builder<NormalPane, ?> pane,
                Page<?> rawPage,
                Function<Object, ? extends Element> rawMapper
        ) {
            pane.addIngredient('.', (Page<T>) rawPage, (Function<? super T, ? extends Element>) rawMapper);
        }

        private static List<String> collectClickActionLines(
                MenuIconSpec icon,
                net.momirealms.sparrow.ui.item.click.ItemClick click
        ) {
            List<String> lines = new ArrayList<>();
            List<String> all = icon.actions().get("all");
            if (all != null) {
                lines.addAll(all);
            }
            if (click.clickType() != null) {
                for (Map.Entry<String, List<String>> entry : icon.actions().entrySet()) {
                    if ("all".equalsIgnoreCase(entry.getKey())) continue;
                    if (MenuAction.mapClickTypes(entry.getKey()).contains(click.clickType())) {
                        lines.addAll(entry.getValue());
                    }
                }
            }
            return lines;
        }

        private static void playNavActions(
                MenuIconSpec icon,
                net.momirealms.sparrow.ui.item.click.ItemClick click,
                MenuSession session,
                @Nullable MenuRegistry registry,
                Runnable pageMove
        ) {
            GuiItems.playClickSound(click.player(), icon.display());
            boolean moved = false;
            MenuRegistry reg = registry != null ? registry : new MenuRegistry();
            for (String line : collectClickActionLines(icon, click)) {
                if (line == null) continue;
                String lower = line.trim().toLowerCase(Locale.ROOT);
                if (lower.startsWith("page:")) {
                    pageMove.run();
                    moved = true;
                } else {
                    MenuAction.compile(line, reg).execute(click, session, reg);
                }
            }
            if (!moved) {
                pageMove.run();
            }
        }

        private static void playBackActions(
                MenuIconSpec icon,
                net.momirealms.sparrow.ui.item.click.ItemClick click,
                MenuSession session,
                @Nullable MenuRegistry registry,
                @Nullable Runnable onBack
        ) {
            GuiItems.playClickSound(click.player(), icon.display());
            boolean navigated = false;
            MenuRegistry reg = registry != null ? registry : new MenuRegistry();
            for (String line : collectClickActionLines(icon, click)) {
                if (line == null) continue;
                String lower = line.trim().toLowerCase(Locale.ROOT);
                if ("back".equals(lower)) {
                    if (onBack != null) {
                        onBack.run();
                    } else {
                        click.window().backOrClose();
                    }
                    navigated = true;
                } else {
                    MenuAction.compile(line, reg).execute(click, session, reg);
                }
            }
            if (!navigated) {
                if (onBack != null) {
                    onBack.run();
                } else {
                    click.window().backOrClose();
                }
            }
        }
    }

    private static @Nullable GuiItemSpec displayOf(@Nullable MenuSpec spec, char symbol) {
        if (spec == null) return null;
        MenuIconSpec icon = spec.icon(symbol);
        return icon != null ? icon.display() : null;
    }

    private static List<String> resolveRows(@Nullable MenuSpec spec, @Nullable List<String> fallbackRows, boolean hasTopRight) {
        if (spec != null && !spec.layout().isEmpty()) {
            return spec.layout();
        }
        if (fallbackRows != null && !fallbackRows.isEmpty()) {
            return fallbackRows;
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
}
