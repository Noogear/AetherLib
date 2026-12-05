package com.aether.gui.menu;

import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.PlaceholderEvalScope;
import com.aether.item.CompiledItemTemplate;
import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.momirealms.sparrow.ui.inventory.VirtualInventory;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.ItemBuilder;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.item.provider.ItemProvider;
import net.momirealms.sparrow.ui.pane.Element;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.Structure;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.visual.animation.TitleAnimationDefinition;
import net.momirealms.sparrow.ui.window.DispenserWindow;
import net.momirealms.sparrow.ui.window.DropperWindow;
import net.momirealms.sparrow.ui.window.HopperWindow;
import net.momirealms.sparrow.ui.window.NormalWindow;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * Pre-compiled declarative menu with automatic non-frozen shared {@link NormalPane} reuse
 * ({@link PaneSharingMode#SHARED_PANE} vs {@link PaneSharingMode#PER_OPEN_PANE}), Per-Locale
 * secondary template caching (P1), pre-compiled extension &amp; fallback templates (P2/P3),
 * frame-scoped render caching (P4), native Sparrow {@link TitleAnimationDefinition},
 * {@code RenderContext#remember(Object)} click binding, and {@code Pane#setBackground} optimization.
 */
public final class CompiledMenu {

    public enum PaneSharingMode {
        /** No per-open stateful components: single compile-time non-frozen NormalPane shared by all viewers. */
        SHARED_PANE,
        /** Contains Page/Tab/Scroll/VirtualInventory or per-open signals: lightweight pane built per open. */
        PER_OPEN_PANE
    }

    private static final Object EMPTY_SENTINEL = new Object();
    private static final int MAX_EXTENSION_TEMPLATE_CACHE = 256;
    private static final int MAX_LOCALIZED_TITLE_CACHE = 32;

    private final MenuSpec spec;
    private final MenuRegistry registry;
    private final Structure sharedStructure;
    private final @Nullable Component staticTitle;
    private final CompiledPlaceholderTemplate[] compiledTitles;
    private final ConcurrentHashMap<Locale, CompiledPlaceholderTemplate[]> localizedTitlesCache = new ConcurrentHashMap<>(4);
    private final ConcurrentHashMap<GuiItemSpec, CompiledItemTemplate> extensionTemplateCache = new ConcurrentHashMap<>(16);
    private final List<MenuAction> openActions;
    private final List<MenuAction> closeActions;
    private final List<MenuIconSpec> layoutIcons;
    private final Map<Character, List<CompiledVariant>> compiledVariantsBySymbol;
    private final Map<Character, CompiledVariant> compiledFallbackBySymbol;
    private final @Nullable Character backgroundFillerSymbol;
    private final @Nullable GuiItemSpec backgroundFillerSpec;
    private volatile @Nullable ItemStack backgroundFillerStack;
    private final PaneSharingMode sharingMode;
    private final @Nullable NormalPane sharedPane;

    CompiledMenu(MenuSpec spec, MenuRegistry registry) {
        this.spec = Objects.requireNonNull(spec, "spec");
        this.registry = Objects.requireNonNull(registry, "registry");
        if (!spec.hasValidLayout()) {
            throw new IllegalArgumentException(spec.layoutError());
        }
        this.sharedStructure = registry.sharedCache().structure(spec.layout());
        this.staticTitle = (!spec.hasAnimatedTitle() && !GuiItems.containsDynamicToken(spec.primaryTitle()))
                ? GuiItems.mm(spec.primaryTitle())
                : null;
        List<String> rawTitles = spec.titles();
        CompiledPlaceholderTemplate[] preTitles = new CompiledPlaceholderTemplate[rawTitles.size()];
        for (int i = 0; i < rawTitles.size(); i++) {
            preTitles[i] = CompiledPlaceholderTemplate.compile(GuiItems.normalizePlaceholders(rawTitles.get(i)));
        }
        this.compiledTitles = preTitles;
        this.openActions = compileActionList(spec.openActions(), registry);
        this.closeActions = compileActionList(spec.closeActions(), registry);

        Map<Character, List<CompiledVariant>> variantMap = new LinkedHashMap<>();
        List<MenuIconSpec> usedIcons = new ArrayList<>();
        boolean requiresPerOpenPane = false;
        for (MenuIconSpec icon : spec.icons().values()) {
            if (!icon.isPureStaticDisplay() || registry.signalsForSymbol(spec.id(), icon.symbol()).length > 0
                    || registry.viewerSignalsForSymbol(spec.id(), icon.symbol()).length > 0) {
                variantMap.put(icon.symbol(), compileVariants(icon));
            } else if (Bukkit.getServer() != null) {
                registry.sharedStaticItem(icon.display());
            }
            if (spec.hasSymbol(icon.symbol())) {
                usedIcons.add(icon);
                if (icon.isDataSource() || icon.isVirtualInventory()) {
                    requiresPerOpenPane = true;
                }
            }
        }
        this.layoutIcons = List.copyOf(usedIcons);
        this.compiledVariantsBySymbol = Map.copyOf(variantMap);

        // P3: Pre-compile all fallback / empty-icon variants once at menu compile time
        Map<Character, CompiledVariant> fallbackMap = new LinkedHashMap<>();
        for (MenuIconSpec icon : spec.icons().values()) {
            if (icon.emptyIcon() != null) {
                MenuIconSpec fb = spec.icon(icon.emptyIcon());
                if (fb != null) {
                    fallbackMap.put(icon.symbol(), compileVariant(fb));
                }
            }
        }
        this.compiledFallbackBySymbol = Map.copyOf(fallbackMap);

        // Optimize pure-static '#' filler onto Pane.setBackground only when layout has no unmapped empty slots
        MenuIconSpec hashIcon = spec.icon('#');
        if (hashIcon != null && hashIcon.isPureStaticDisplay() && spec.hasSymbol('#')
                && registry.signalsForSymbol(spec.id(), '#').length == 0
                && registry.viewerSignalsForSymbol(spec.id(), '#').length == 0
                && registry.sharedSubPane(spec.id(), '#') == null
                && allLayoutSymbolsMapped(spec, registry)) {
            this.backgroundFillerSymbol = '#';
            this.backgroundFillerSpec = hashIcon.display();
            this.backgroundFillerStack = Bukkit.getServer() != null
                    ? GuiItems.fromSpec(hashIcon.display(), Material.GRAY_STAINED_GLASS_PANE, Component.text(" "), List.of(), false, null)
                    : null;
        } else {
            this.backgroundFillerSymbol = null;
            this.backgroundFillerSpec = null;
            this.backgroundFillerStack = null;
        }

        // Plan 2 §1.2: Automatically build a single shared non-frozen NormalPane for Tier 1 menus
        if (!requiresPerOpenPane) {
            this.sharingMode = PaneSharingMode.SHARED_PANE;
            this.sharedPane = buildSharedNonFrozenPane();
        } else {
            this.sharingMode = PaneSharingMode.PER_OPEN_PANE;
            this.sharedPane = null;
        }
    }

    private static boolean allLayoutSymbolsMapped(MenuSpec spec, MenuRegistry registry) {
        for (String row : spec.layout()) {
            if (row == null) continue;
            for (int i = 0; i < row.length(); i++) {
                char ch = row.charAt(i);
                if (spec.icons().containsKey(ch) || registry.sharedSubPane(spec.id(), ch) != null) {
                    continue;
                }
                return false;
            }
        }
        return true;
    }

    private ItemProvider backgroundProvider() {
        ItemStack baked = this.backgroundFillerStack;
        if (baked != null) {
            return ItemProvider.constant(baked);
        }
        return ItemProvider.sync(ctx -> {
            ItemStack cached = this.backgroundFillerStack;
            if (cached == null) {
                cached = GuiItems.fromSpec(backgroundFillerSpec, Material.GRAY_STAINED_GLASS_PANE, Component.text(" "), List.of(), false, null);
                this.backgroundFillerStack = cached;
            }
            return cached;
        });
    }

    private NormalPane buildSharedNonFrozenPane() {
        Pane.Builder<NormalPane, ?> pane = Pane.builder(sharedStructure);
        if (backgroundFillerSymbol != null) {
            pane.setBackground(backgroundProvider());
        }
        for (MenuIconSpec icon : layoutIcons) {
            char symbol = icon.symbol();
            if (backgroundFillerSymbol != null && symbol == backgroundFillerSymbol) {
                continue;
            }
            Pane sharedSubPane = registry.sharedSubPane(spec.id(), symbol);
            if (sharedSubPane != null) {
                pane.addIngredient(symbol, sharedSubPane);
                continue;
            }
            pane.addIngredient(symbol, compileStaticOrSharedIcon(icon, List.of(), List.of(), List.of()));
        }
        for (Map.Entry<Character, Pane> subEntry : registry.sharedSubPanes().entrySet()) {
            char symbol = subEntry.getKey();
            if (!spec.icons().containsKey(symbol) && sharedStructure.contains(String.valueOf(symbol))) {
                pane.addIngredient(symbol, subEntry.getValue());
            }
        }
        // Invariant: NEVER call setFrozen(true) on interactive shared panes!
        return pane.build();
    }

    public PaneSharingMode sharingMode() {
        return sharingMode;
    }

    public @Nullable NormalPane sharedPane() {
        return sharedPane;
    }

    public void clearLocalizedCaches() {
        localizedTitlesCache.clear();
        for (List<CompiledVariant> list : compiledVariantsBySymbol.values()) {
            for (CompiledVariant v : list) {
                if (v.template != null) v.template.clearLocalizedCache();
            }
        }
        for (CompiledVariant fb : compiledFallbackBySymbol.values()) {
            if (fb.template != null) fb.template.clearLocalizedCache();
        }
        for (CompiledItemTemplate tpl : extensionTemplateCache.values()) {
            tpl.clearLocalizedCache();
        }
    }

    public MenuSpec spec() {
        return spec;
    }

    public Structure structure() {
        return sharedStructure;
    }

    public void open(Player player) {
        open(player, MenuSession.EMPTY);
    }

    public void open(Player player, MenuSession session) {
        openOrNavigate(null, player, null, session, null);
    }

    public void navigateFrom(Window currentWindow, Player player, MenuSession session) {
        openOrNavigate(currentWindow, player, null, session, null);
    }

    public void openOrNavigate(@Nullable Window parent, Player player, MenuSession session) {
        openOrNavigate(parent, player, null, session, null);
    }

    public void openOrNavigate(
            @Nullable Window parent,
            Player player,
            @Nullable Component titleOverride,
            MenuSession session,
            @Nullable Consumer<NormalWindow.Builder> customizer
    ) {
        try (PlaceholderEvalScope ignored = PlaceholderEvalScope.open()) {
            MenuSession safeSession = session != null ? session : MenuSession.EMPTY;
            Pane pane = buildPane(player, safeSession);
            Consumer<NormalWindow.Builder> mergedCustomizer = combineCustomizers(safeSession.windowCustomizer(), customizer);
            openPane(parent, player, pane, titleOverride, safeSession, mergedCustomizer);
        }
    }

    public void openCustomPane(Player player, Pane customPane, MenuSession session) {
        openPane(null, player, customPane, null, session, null);
    }

    public void openCustomPane(
            @Nullable Window parent,
            Player player,
            Pane customPane,
            @Nullable Component titleOverride,
            MenuSession session,
            @Nullable Consumer<NormalWindow.Builder> customizer
    ) {
        MenuSession safeSession = session != null ? session : MenuSession.EMPTY;
        openPane(parent, player, customPane, titleOverride, safeSession, combineCustomizers(safeSession.windowCustomizer(), customizer));
    }

    private Pane buildPane(Player player, MenuSession session) {
        if (sharedPane != null && !session.hasPerOpenBindings()) {
            return sharedPane;
        }
        Pane.Builder<NormalPane, ?> pane = Pane.builder(sharedStructure);
        if (backgroundFillerSymbol != null) {
            pane.setBackground(backgroundProvider());
        }
        List<Signal<?>> pageSignals = null;

        // Pass 1: Bind data sources and virtual inventories first so bound Pages & signals exist
        // when compiling navigation / reactive sibling icons in Pass 2.
        for (MenuIconSpec icon : layoutIcons) {
            char symbol = icon.symbol();
            if (icon.isDataSource()) {
                Page<?> page = bindDataSource(pane, icon, player, session);
                if (page != null) {
                    if (pageSignals == null) pageSignals = new ArrayList<>(4);
                    pageSignals.add(page.page());
                    pageSignals.add(page.count());
                }
            } else if (icon.isVirtualInventory()) {
                VirtualInventory inv = session.virtualInventory(icon.inventoryId());
                if (inv != null) {
                    pane.addIngredient(symbol, inv);
                }
            }
        }

        List<Signal<?>> sessionSignals = session.signals();
        List<KeyedSignal<UUID, ?>> sessionViewerSignals = session.viewerSignals();

        // Pass 2: Bind all regular icons (reusing shared static items where possible)
        List<Signal<?>> boundPageSignals = pageSignals != null ? pageSignals : List.of();
        for (MenuIconSpec icon : layoutIcons) {
            char symbol = icon.symbol();
            if (icon.isDataSource() || icon.isVirtualInventory()) {
                continue;
            }
            if (backgroundFillerSymbol != null && symbol == backgroundFillerSymbol) {
                continue;
            }
            Pane sharedSubPane = registry.sharedSubPane(spec.id(), symbol);
            if (sharedSubPane != null) {
                pane.addIngredient(symbol, sharedSubPane);
                continue;
            }
            pane.addIngredient(symbol, compileStaticOrSharedIcon(icon, sessionSignals, sessionViewerSignals, boundPageSignals));
        }

        for (Map.Entry<Character, Pane> subEntry : registry.sharedSubPanes().entrySet()) {
            char symbol = subEntry.getKey();
            if (!spec.icons().containsKey(symbol) && sharedStructure.contains(String.valueOf(symbol))) {
                pane.addIngredient(symbol, subEntry.getValue());
            }
        }

        return pane.build();
    }

    @SuppressWarnings("unchecked")
    private <T> @Nullable Page<?> bindDataSource(
            Pane.Builder<NormalPane, ?> pane,
            MenuIconSpec icon,
            Player viewer,
            MenuSession windowSession
    ) {
        if (icon.isExtensionSource()) {
            return bindExtensionDataSource(pane, icon, viewer, windowSession);
        }
        MenuDataSource<T> rawSource = (MenuDataSource<T>) registry.dataSource(icon.source());
        if (rawSource == null) {
            return null;
        }
        int pageSize = Math.max(1, spec.countSymbol(icon.symbol()));
        List<CompiledVariant> variants = compiledVariantsBySymbol.getOrDefault(icon.symbol(), List.of());
        long throttle = icon.throttleMs() >= 0L ? icon.throttleMs() : spec.minClickDelayMs();
        @Nullable Item emptyItem = buildEmptyItem(icon, viewer, windowSession);
        List<Signal<?>> extraSignals = windowSession.signals();
        List<KeyedSignal<UUID, ?>> extraViewerSignals = windowSession.viewerSignals();

        if (rawSource instanceof MenuDataSource.ListSource<T> listSrc) {
            List<T> items = listSrc.loader().apply(viewer, windowSession);
            if (items == null || items.isEmpty()) {
                Page<Item> emptyPage = Page.of(emptyItem != null ? List.of(emptyItem) : List.of(), pageSize);
                bindPageToSession(icon, windowSession, emptyPage);
                pane.addIngredient(icon.symbol(), emptyPage);
                return emptyPage;
            }
            Page<T> page = Page.of(items, pageSize);
            bindPageToSession(icon, windowSession, page);
            pane.addIngredient(icon.symbol(), page, item -> {
                EntryData entry = listSrc.projector().project(viewer, windowSession, item);
                return Element.item(buildDataSourceItem(icon, variants, entry, item, extraSignals, extraViewerSignals, throttle));
            });
            return page;
        }

        if (rawSource instanceof MenuDataSource.ViewerReactiveSource<T> viewerSrc) {
            List<T> items = viewerSrc.loader().apply(viewer, windowSession);
            if (items == null || items.isEmpty()) {
                Page<Item> emptyPage = Page.of(emptyItem != null ? List.of(emptyItem) : List.of(), pageSize);
                bindPageToSession(icon, windowSession, emptyPage);
                pane.addIngredient(icon.symbol(), emptyPage);
                return emptyPage;
            }
            Page<T> page = Page.of(items, pageSize);
            bindPageToSession(icon, windowSession, page);
            List<KeyedSignal<UUID, ?>> combinedViewerSignals = new ArrayList<>(extraViewerSignals.size() + 1);
            combinedViewerSignals.add(viewerSrc.viewerSignal());
            combinedViewerSignals.addAll(extraViewerSignals);
            pane.addIngredient(icon.symbol(), page, item -> {
                Item built = buildLiveViewerDataSourceItem(icon, variants, viewerSrc.projector(), windowSession, item, extraSignals, combinedViewerSignals, throttle);
                return Element.item(built);
            });
            return page;
        }

        if (rawSource instanceof MenuDataSource.SignalSource<T> sigSrc) {
            Signal<List<T>> sourceSignal = sigSrc.signalFactory().apply(viewer, windowSession);
            Signal<List<Object>> wrapped = sourceSignal.map(list -> {
                if (list == null || list.isEmpty()) {
                    return emptyItem != null ? List.of(EMPTY_SENTINEL) : List.of();
                }
                return new ArrayList<>(list);
            });
            Page<Object> page = Page.of(wrapped, pageSize);
            bindPageToSession(icon, windowSession, page);
            pane.addIngredient(icon.symbol(), page, rawObj -> {
                if (rawObj == EMPTY_SENTINEL) {
                    return Element.item(emptyItem != null ? emptyItem : Item.EMPTY);
                }
                T typed = (T) rawObj;
                EntryData entry = sigSrc.projector().project(viewer, windowSession, typed);
                return Element.item(buildDataSourceItem(icon, variants, entry, typed, extraSignals, extraViewerSignals, throttle));
            });
            return page;
        }

        if (rawSource instanceof MenuDataSource.AsyncSource<T> asyncSrc) {
            Page<Object> page = Page.async(
                    asyncSrc.executorProvider().apply(viewer, windowSession),
                    pageIndex -> {
                        List<T> fetched = asyncSrc.pageFetcher().fetch(viewer, windowSession, pageIndex, pageSize);
                        if ((fetched == null || fetched.isEmpty()) && pageIndex == 0 && emptyItem != null) {
                            return List.of(EMPTY_SENTINEL);
                        }
                        return fetched != null ? new ArrayList<>(fetched) : List.of();
                    },
                    () -> {
                        int count = asyncSrc.countSupplier().count(viewer, windowSession);
                        return (count <= 0 && emptyItem != null) ? 1 : count;
                    }
            );
            bindPageToSession(icon, windowSession, page);
            if (asyncSrc.prefetchNext() && page.count().get() > 1) {
                page.prefetch(Math.min(page.page().get() + 1, page.count().get() - 1));
            }
            pane.addIngredient(icon.symbol(), page, rawObj -> {
                if (rawObj == EMPTY_SENTINEL) {
                    return Element.item(emptyItem != null ? emptyItem : Item.EMPTY);
                }
                T item = (T) rawObj;
                EntryData entry = asyncSrc.projector().project(viewer, windowSession, item);
                return Element.item(buildDataSourceItem(icon, variants, entry, item, extraSignals, extraViewerSignals, throttle));
            });
            return page;
        }

        return null;
    }

    private Page<?> bindExtensionDataSource(
            Pane.Builder<NormalPane, ?> pane,
            MenuIconSpec icon,
            Player viewer,
            MenuSession windowSession
    ) {
        String rawSrc = icon.source();
        String targetMenu = (rawSrc != null && rawSrc.startsWith("ext:") && rawSrc.length() > 4)
                ? rawSrc.substring(4).trim()
                : spec.id();
        java.util.Set<String> pinnedIds = new java.util.HashSet<>();
        for (MenuIconSpec s : spec.icons().values()) {
            if (s.isPinnedExtension()) {
                pinnedIds.add(s.extensionRef());
            }
        }
        List<MenuExtensionItem> visible = new ArrayList<>();
        for (MenuExtensionItem ext : registry.menuExtensions(targetMenu)) {
            if (!pinnedIds.contains(ext.id()) && ext.isVisible(viewer, windowSession, registry)) {
                visible.add(ext);
            }
        }
        int pageSize = Math.max(1, spec.countSymbol(icon.symbol()));
        long throttle = icon.throttleMs() >= 0L ? icon.throttleMs() : spec.minClickDelayMs();
        @Nullable Item emptyItem = buildEmptyItem(icon, viewer, windowSession);
        if (visible.isEmpty()) {
            Page<Item> emptyPage = Page.of(emptyItem != null ? List.of(emptyItem) : List.of(), pageSize);
            bindPageToSession(icon, windowSession, emptyPage);
            pane.addIngredient(icon.symbol(), emptyPage);
            return emptyPage;
        }
        Page<MenuExtensionItem> page = Page.of(visible, pageSize);
        bindPageToSession(icon, windowSession, page);
        pane.addIngredient(icon.symbol(), page, ext -> {
            ItemBuilder b = Item.builder()
                    .setItemProvider(ctx -> renderExtensionItem(ext, ctx.player(), windowSession));
            if (throttle > 0L) {
                b.addClickGuard(ItemGuards.throttle(throttle));
            }
            if (ext.clickHandler() != null) {
                b.addClickHandler(click -> ext.clickHandler().accept(
                        new ActionContext(click, click.player(), windowSession, registry, List.of())
                ));
            }
            return Element.item(b.build());
        });
        return page;
    }

    private void bindPageToSession(MenuIconSpec icon, MenuSession session, Page<?> page) {
        if (session.initialPage() > 0) {
            int total = Math.max(1, page.count().get());
            page.setPage(Math.min(session.initialPage(), total - 1));
        }
        session.bindPage(icon.source(), page);
    }

    private @Nullable Item buildEmptyItem(MenuIconSpec listIcon, Player viewer, MenuSession session) {
        Character emptySym = listIcon.emptyIcon();
        if (emptySym == null) {
            return null;
        }
        MenuIconSpec emptySpec = spec.icon(emptySym);
        if (emptySpec == null) {
            return null;
        }
        return compileStaticOrSharedIcon(emptySpec, session.signals(), session.viewerSignals(), List.of());
    }

    private Item buildDataSourceItem(
            MenuIconSpec iconSpec,
            List<CompiledVariant> variants,
            EntryData entry,
            @Nullable Object rawItem,
            List<Signal<?>> extraSignals,
            List<KeyedSignal<UUID, ?>> extraViewerSignals,
            long throttle
    ) {
        MenuSession entrySession = entry.session();
        Object remembered = entry.rememberedValue() != null ? entry.rememberedValue() : rawItem;
        ItemBuilder builder = Item.builder()
                .setItemProvider(ctx -> {
                    if (remembered != null) {
                        ctx.remember(remembered);
                    }
                    return renderEntryStack(iconSpec, variants, entry, ctx.player());
                });
        for (Signal<?> sig : extraSignals) {
            builder.dependsOn(sig);
        }
        for (KeyedSignal<UUID, ?> ks : extraViewerSignals) {
            builder.dependsOn(ks, ctx -> ctx.player().getUniqueId());
        }
        if (throttle > 0L && iconSpec.hasActions()) {
            builder.addClickGuard(ItemGuards.throttle(throttle));
        }
        if (iconSpec.hasActions()) {
            builder.addClickHandler(click -> {
                CompiledVariant active = selectVariant(variants, click.player(), entrySession);
                if (active != null) {
                    active.dispatchClick(click, entrySession, registry);
                }
            });
        }
        return builder.build();
    }

    private <T> Item buildLiveViewerDataSourceItem(
            MenuIconSpec iconSpec,
            List<CompiledVariant> variants,
            MenuDataSource.EntryProjector<T> projector,
            MenuSession windowSession,
            T item,
            List<Signal<?>> extraSignals,
            List<KeyedSignal<UUID, ?>> viewerSignals,
            long throttle
    ) {
        ItemBuilder builder = Item.builder()
                .setItemProvider(ctx -> {
                    EntryData fresh = projector.project(ctx.player(), windowSession, item);
                    Object toRemember = fresh.rememberedValue() != null ? fresh.rememberedValue() : fresh;
                    ctx.remember(toRemember);
                    return renderEntryStack(iconSpec, variants, fresh, ctx.player());
                });
        for (Signal<?> sig : extraSignals) {
            builder.dependsOn(sig);
        }
        for (KeyedSignal<UUID, ?> ks : viewerSignals) {
            builder.dependsOn(ks, ctx -> ctx.player().getUniqueId());
        }
        if (throttle > 0L && iconSpec.hasActions()) {
            builder.addClickGuard(ItemGuards.throttle(throttle));
        }
        if (iconSpec.hasActions()) {
            builder.addClickHandler(click -> {
                Object remembered = click.window() != null ? click.window().rememberedAt(click.windowSlot()) : null;
                EntryData resolved = remembered instanceof EntryData ed
                        ? ed
                        : projector.project(click.player(), windowSession, item);
                CompiledVariant active = selectVariant(variants, click.player(), resolved.session());
                if (active != null) {
                    active.dispatchClick(click, resolved.session(), registry);
                }
            });
        }
        return builder.build();
    }

    private ItemStack renderEntryStack(
            MenuIconSpec iconSpec,
            List<CompiledVariant> variants,
            EntryData entry,
            Player viewer
    ) {
        MenuSession entrySession = entry.session();
        CompiledVariant active = selectVariant(variants, viewer, entrySession);
        if (active == null) {
            return ItemStack.empty();
        }
        ItemStack prototype = entry.prototype();
        if (prototype == null && entry.iconOverride() != null && !entry.iconOverride().isBlank()) {
            prototype = GuiItems.iconButton(entry.iconOverride(), Material.STONE, null, List.of(), false);
        }
        if (active.template == null) {
            return prototype != null ? prototype.clone() : ItemStack.empty();
        }
        MenuSession.ResolvedRender render = entrySession.resolveRender(viewer);
        OfflinePlayer skull = entry.skullOwner() != null ? entry.skullOwner() : viewer;
        Locale locale = registry.resolveLocale(viewer);
        UnaryOperator<String> langPre = s -> MenuLocalization.expand(s, locale, registry.messages());
        return active.template.renderOntoLocalized(
                prototype,
                iconSpec.appendLore(),
                skull,
                viewer,
                locale,
                render.multiLineLore(),
                langPre,
                render.resolvers()
        );
    }

    private void openPane(
            @Nullable Window parent,
            Player player,
            Pane pane,
            @Nullable Component titleOverride,
            MenuSession session,
            @Nullable Consumer<NormalWindow.Builder> customizer
    ) {
        try (PlaceholderEvalScope ignored = PlaceholderEvalScope.open()) {
            Window.Builder<?, ?> builder = buildWindow(pane, player, titleOverride, session);
            if (customizer != null && builder instanceof NormalWindow.Builder normalBuilder) {
                customizer.accept(normalBuilder);
            }
            if (parent != null) {
                parent.navigate(builder);
            } else {
                builder.open(player);
            }
        }
    }

    private Window.Builder<?, ?> buildWindow(
            Pane pane,
            Player player,
            @Nullable Component titleOverride,
            @Nullable MenuSession session
    ) {
        MenuSession safeSession = session != null ? session : MenuSession.EMPTY;
        Component title = titleOverride != null ? titleOverride : resolveTitle(player, safeSession, 0);
        Window.Builder<?, ?> builder = switch (spec.type()) {
            case HOPPER -> HopperWindow.builder().setUpperPane(pane);
            case DISPENSER -> DispenserWindow.builder().setUpperPane(pane);
            case DROPPER -> DropperWindow.builder().setUpperPane(pane);
            case CHEST -> NormalWindow.builder().setUpperPane(pane);
        };
        builder.setTitle(title)
                .setSessionKind(safeSession.sessionKind())
                .setBackOnPlayerClose(spec.backOnClose())
                .setData(safeSession);
        if (safeSession.offhandFrozen()) {
            builder.addModifier(w -> w.offhandFrozen(true));
        }
        if (safeSession.outsideClickHandler() != null) {
            builder.addOutsideClickHandler(safeSession.outsideClickHandler());
        }
        if (safeSession.sessionEndHandler() != null) {
            builder.addSessionEndHandler(safeSession.sessionEndHandler());
        }
        if (!openActions.isEmpty()) {
            builder.addOpenHandler(w -> MenuAction.executeChain(openActions, null, player, safeSession, registry));
        }
        if (!closeActions.isEmpty()) {
            builder.addCloseHandler((w, reason) -> MenuAction.executeChain(closeActions, null, player, safeSession, registry));
        }
        // Plan 2 §2.4: Replaced manual player scheduler title loop with Sparrow native TitleAnimationDefinition
        if (titleOverride == null && spec.hasAnimatedTitle()) {
            long period = Math.max(10L, spec.titleUpdateTicks());
            List<Component> frames = new ArrayList<>(spec.titles().size());
            for (int i = 0; i < spec.titles().size(); i++) {
                frames.add(resolveTitle(player, safeSession, i));
            }
            TitleAnimationDefinition animation = TitleAnimationDefinition.loop(period, frames);
            builder.addOpenHandler(window -> window.playTitleAnimation(animation));
        }
        return builder;
    }

    private Component resolveTitle(Player player, MenuSession session, int index) {
        if (staticTitle != null && index == 0) {
            return staticTitle;
        }
        int slot = index % spec.titles().size();
        Locale locale = registry.resolveLocale(player);
        TagResolver[] resolvers = session.resolveRender(player).resolvers();
        if (locale != null && registry.messages() != null) {
            CompiledPlaceholderTemplate[] localized = localizedTitlesCache.get(locale);
            if (localized == null) {
                if (localizedTitlesCache.size() >= MAX_LOCALIZED_TITLE_CACHE) {
                    localizedTitlesCache.clear();
                }
                localized = localizedTitlesCache.computeIfAbsent(locale, loc -> {
                    List<String> rawTitles = spec.titles();
                    CompiledPlaceholderTemplate[] arr = new CompiledPlaceholderTemplate[rawTitles.size()];
                    for (int i = 0; i < rawTitles.size(); i++) {
                        String expanded = MenuLocalization.expand(rawTitles.get(i), loc, registry.messages());
                        arr[i] = CompiledPlaceholderTemplate.compile(GuiItems.normalizePlaceholders(expanded));
                    }
                    return arr;
                });
            }
            if (slot < localized.length) {
                return GuiItems.mmWithCompiled(localized[slot], player, player, resolvers);
            }
        }
        if (slot < compiledTitles.length) {
            return GuiItems.mmWithCompiled(compiledTitles[slot], player, player, resolvers);
        }
        return GuiItems.mmWithPlaceholders(player, player, spec.titles().get(slot), resolvers);
    }

    private Item compileStaticOrSharedIcon(
            MenuIconSpec iconSpec,
            List<Signal<?>> sessionSignals,
            List<KeyedSignal<UUID, ?>> sessionViewerSignals,
            List<Signal<?>> pageSignals
    ) {
        Signal<?>[] boundSignals = registry.signalsForSymbol(spec.id(), iconSpec.symbol());
        KeyedSignal<UUID, ?>[] boundViewerSignals = registry.viewerSignalsForSymbol(spec.id(), iconSpec.symbol());
        boolean pureStatic = iconSpec.isPureStaticDisplay();
        if (pureStatic && boundSignals.length == 0 && boundViewerSignals.length == 0) {
            return registry.sharedStaticItem(iconSpec.display());
        }

        List<CompiledVariant> compiled = compiledVariantsBySymbol.get(iconSpec.symbol());
        List<CompiledVariant> variants = compiled != null ? compiled : compileVariants(iconSpec);
        CompiledVariant primary = variants.getLast();

        CompiledVariant fallbackVariant = compiledFallbackBySymbol.get(iconSpec.symbol());
        if (iconSpec.isPinnedExtension()) {
            return compilePinnedExtensionIcon(iconSpec, fallbackVariant, sessionSignals, sessionViewerSignals, pageSignals);
        }

        boolean hasExternalSignals = boundSignals.length > 0 || boundViewerSignals.length > 0
                || !sessionSignals.isEmpty() || !sessionViewerSignals.isEmpty() || !pageSignals.isEmpty();

        ItemBuilder builder = Item.builder();

        if (!hasExternalSignals
                && iconSpec.visibleIf() == null
                && variants.size() == 1
                && primary.condition == MenuCondition.ALWAYS_TRUE
                && MenuIconSpec.isDisplayStatic(primary.display)
                && iconSpec.updateTicks() == 0
                && !iconSpec.refreshOnClick()
                && Bukkit.getServer() != null) {
            ItemStack constant = primary.staticStack != null
                    ? primary.staticStack
                    : GuiItems.fromSpec(primary.display, Material.STONE, null, List.of(), false, null);
            builder.setItemProviderConstant(constant);
        } else {
            builder.setItemProvider(ctx -> {
                Player viewer = ctx.player();
                MenuSession session = extractSession(ctx.window);
                if (iconSpec.visibleIf() != null && !registry.evaluateCondition(iconSpec.visibleIf(), viewer, session)) {
                    return renderVariantStack(fallbackVariant, viewer, session);
                }
                CompiledVariant active = selectVariant(variants, viewer, session);
                return renderVariantStack(active, viewer, session);
            });
        }

        if (iconSpec.updateTicks() > 0) {
            builder.updatePeriodically(iconSpec.updateTicks());
        }
        if (iconSpec.refreshOnClick()) {
            builder.updateOnClick();
        }

        if (boundSignals.length > 0) {
            builder.dependsOn(boundSignals);
        }
        for (KeyedSignal<UUID, ?> ks : boundViewerSignals) {
            builder.dependsOn(ks, ctx -> ctx.player().getUniqueId());
        }
        for (Signal<?> sig : sessionSignals) {
            builder.dependsOn(sig);
        }
        for (KeyedSignal<UUID, ?> ks : sessionViewerSignals) {
            builder.dependsOn(ks, ctx -> ctx.player().getUniqueId());
        }
        for (Signal<?> sig : pageSignals) {
            builder.dependsOn(sig);
        }

        long throttle = iconSpec.throttleMs() >= 0L ? iconSpec.throttleMs() : spec.minClickDelayMs();
        if (throttle > 0L && iconSpec.hasActions()) {
            builder.addClickGuard(ItemGuards.throttle(throttle));
        }

        if (iconSpec.hasActions()) {
            builder.addClickHandler(click -> {
                MenuSession session = extractSession(click.window());
                if (iconSpec.visibleIf() != null && !registry.evaluateCondition(iconSpec.visibleIf(), click.player(), session)) {
                    return;
                }
                CompiledVariant active = selectVariant(variants, click.player(), session);
                if (active != null) {
                    active.dispatchClick(click, session, registry);
                }
            });
        }

        return builder.build();
    }

    private ItemStack renderVariantStack(@Nullable CompiledVariant variant, Player viewer, MenuSession session) {
        if (variant == null || variant.template == null) {
            return ItemStack.empty();
        }
        if (variant.staticStack != null) {
            return variant.staticStack;
        }
        MenuSession.ResolvedRender render = session.resolveRender(viewer);
        Locale locale = registry.resolveLocale(viewer);
        UnaryOperator<String> langPre = s -> MenuLocalization.expand(s, locale, registry.messages());
        return variant.template.renderLocalized(viewer, viewer, locale, render.multiLineLore(), langPre, render.resolvers());
    }

    private ItemStack renderExtensionItem(MenuExtensionItem ext, Player viewer, MenuSession session) {
        GuiItemSpec display = ext.displaySupplier().apply(session);
        if (display == null) {
            return ItemStack.empty();
        }
        // P2: Bounded pre-compiled template cache for extension items (0 compile cost on render hot path)
        CompiledItemTemplate template = extensionTemplateCache.get(display);
        if (template == null) {
            if (extensionTemplateCache.size() >= MAX_EXTENSION_TEMPLATE_CACHE) {
                extensionTemplateCache.clear();
            }
            template = extensionTemplateCache.computeIfAbsent(display, spec -> CompiledItemTemplate.compile(spec, Material.STONE));
        }
        MenuSession.ResolvedRender render = session.resolveRender(viewer);
        Locale locale = registry.resolveLocale(viewer);
        UnaryOperator<String> langPre = s -> MenuLocalization.expand(s, locale, registry.messages());
        return template.renderLocalized(viewer, viewer, locale, render.multiLineLore(), langPre, render.resolvers());
    }

    private Item compilePinnedExtensionIcon(
            MenuIconSpec iconSpec,
            @Nullable CompiledVariant fallbackVariant,
            List<Signal<?>> sessionSignals,
            List<KeyedSignal<UUID, ?>> sessionViewerSignals,
            List<Signal<?>> pageSignals
    ) {
        ItemBuilder builder = Item.builder()
                .setItemProvider(ctx -> {
                    Player viewer = ctx.player();
                    MenuSession session = extractSession(ctx.window);
                    if (iconSpec.visibleIf() != null && !registry.evaluateCondition(iconSpec.visibleIf(), viewer, session)) {
                        return renderVariantStack(fallbackVariant, viewer, session);
                    }
                    MenuExtensionItem ext = registry.findMenuExtension(spec.id(), iconSpec.extensionRef()).orElse(null);
                    if (ext == null || !ext.isVisible(viewer, session, registry)) {
                        return renderVariantStack(fallbackVariant, viewer, session);
                    }
                    return renderExtensionItem(ext, viewer, session);
                });
        for (Signal<?> sig : sessionSignals) builder.dependsOn(sig);
        for (KeyedSignal<UUID, ?> ks : sessionViewerSignals) builder.dependsOn(ks, ctx -> ctx.player().getUniqueId());
        for (Signal<?> sig : pageSignals) builder.dependsOn(sig);
        long throttle = iconSpec.throttleMs() >= 0L ? iconSpec.throttleMs() : spec.minClickDelayMs();
        if (throttle > 0L) {
            builder.addClickGuard(ItemGuards.throttle(throttle));
        }
        builder.addClickHandler(click -> {
            MenuSession session = extractSession(click.window());
            if (iconSpec.visibleIf() != null && !registry.evaluateCondition(iconSpec.visibleIf(), click.player(), session)) {
                return;
            }
            MenuExtensionItem ext = registry.findMenuExtension(spec.id(), iconSpec.extensionRef()).orElse(null);
            if (ext != null && ext.isVisible(click.player(), session, registry) && ext.clickHandler() != null) {
                ext.clickHandler().accept(new ActionContext(click, click.player(), session, registry, List.of()));
            }
        });
        return builder.build();
    }

    private List<CompiledVariant> compileVariants(MenuIconSpec iconSpec) {
        CompiledVariant primary = compileVariant(iconSpec);
        List<CompiledVariant> variants = new ArrayList<>(iconSpec.subIcons().size() + 1);
        for (MenuIconSpec sub : iconSpec.subIcons()) {
            variants.add(compileVariant(sub));
        }
        variants.add(primary);
        return List.copyOf(variants);
    }

    private CompiledVariant compileVariant(MenuIconSpec iconSpec) {
        MenuCondition exprCond = MenuCondition.compile(iconSpec.condition(), registry.conditionEvaluators());
        String perm = iconSpec.permission();
        MenuCondition cond = (perm != null && !perm.isBlank())
                ? (player, session) -> player != null && player.hasPermission(perm) && exprCond.test(player, session)
                : exprCond;

        ItemStack staticStack = (Bukkit.getServer() != null && iconSpec.display() != null && MenuIconSpec.isDisplayStatic(iconSpec.display()))
                ? GuiItems.fromSpec(iconSpec.display(), Material.STONE, null, List.of(), false, null)
                : null;

        List<MenuAction> allActions = compileActionList(iconSpec.actions().get("all"), registry);
        EnumMap<ClickType, List<MenuAction>> byClick = new EnumMap<>(ClickType.class);
        for (Map.Entry<String, List<String>> e : iconSpec.actions().entrySet()) {
            if ("all".equalsIgnoreCase(e.getKey())) continue;
            List<MenuAction> compiled = compileActionList(e.getValue(), registry);
            if (compiled.isEmpty()) continue;
            for (ClickType ct : MenuAction.mapClickTypes(e.getKey())) {
                byClick.merge(ct, compiled, (a, b) -> {
                    List<MenuAction> merged = new ArrayList<>(a.size() + b.size());
                    merged.addAll(a);
                    merged.addAll(b);
                    return List.copyOf(merged);
                });
            }
        }
        CompiledItemTemplate template = iconSpec.display() != null ? CompiledItemTemplate.compile(iconSpec.display(), Material.STONE) : null;
        return new CompiledVariant(cond, iconSpec.display(), template, staticStack, allActions, byClick);
    }

    private static List<MenuAction> compileActionList(@Nullable List<String> raw, MenuRegistry registry) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<MenuAction> out = new ArrayList<>(raw.size());
        for (String line : raw) {
            MenuAction action = MenuAction.compile(line, registry);
            if (action != MenuAction.NOOP) {
                out.add(action);
            }
        }
        return List.copyOf(out);
    }

    private static @Nullable CompiledVariant selectVariant(
            List<CompiledVariant> variants,
            @Nullable Player player,
            MenuSession session
    ) {
        for (int i = 0, n = variants.size(); i < n; i++) {
            CompiledVariant v = variants.get(i);
            if (v.condition.test(player, session)) {
                return v;
            }
        }
        return null;
    }

    private static MenuSession extractSession(@Nullable Window window) {
        if (window == null) {
            return MenuSession.EMPTY;
        }
        MenuSession data = window.data(MenuSession.class);
        return data != null ? data : MenuSession.EMPTY;
    }

    private static @Nullable Consumer<NormalWindow.Builder> combineCustomizers(
            @Nullable Consumer<NormalWindow.Builder> first,
            @Nullable Consumer<NormalWindow.Builder> second
    ) {
        if (first == null) return second;
        if (second == null) return first;
        return first.andThen(second);
    }

    private static TagResolver[] mergePlayerResolver(@Nullable Player player, TagResolver[] extra) {
        if (player == null) {
            return extra;
        }
        TagResolver playerTag = Placeholder.unparsed("player", player.getName());
        if (extra == null || extra.length == 0) {
            return new TagResolver[]{playerTag};
        }
        TagResolver[] merged = new TagResolver[extra.length + 1];
        System.arraycopy(extra, 0, merged, 0, extra.length);
        merged[extra.length] = playerTag;
        return merged;
    }

    private record CompiledVariant(
            MenuCondition condition,
            @Nullable GuiItemSpec display,
            @Nullable CompiledItemTemplate template,
            @Nullable ItemStack staticStack,
            List<MenuAction> allActions,
            EnumMap<ClickType, List<MenuAction>> byClickType
    ) {
        void dispatchClick(ItemClick click, MenuSession session, MenuRegistry registry) {
            if (template != null && template.clickSound() != null) {
                click.player().playSound(template.clickSound());
            }
            List<MenuAction> specific = byClickType.get(click.clickType());
            if (specific == null || specific.isEmpty()) {
                MenuAction.executeChain(allActions, click, click.player(), session, registry);
                return;
            }
            if (allActions.isEmpty()) {
                MenuAction.executeChain(specific, click, click.player(), session, registry);
                return;
            }
            List<MenuAction> merged = new ArrayList<>(allActions.size() + specific.size());
            merged.addAll(allActions);
            merged.addAll(specific);
            MenuAction.executeChain(merged, click, click.player(), session, registry);
        }
    }
}
