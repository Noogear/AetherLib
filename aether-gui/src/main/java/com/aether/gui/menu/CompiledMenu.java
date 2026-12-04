package com.aether.gui.menu;

import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.PlaceholderEvalScope;
import com.aether.item.CompiledItemTemplate;
import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.momirealms.sparrow.ui.inventory.VirtualInventory;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.ItemBuilder;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.pane.Element;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.Structure;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.DispenserWindow;
import net.momirealms.sparrow.ui.window.DropperWindow;
import net.momirealms.sparrow.ui.window.HopperWindow;
import net.momirealms.sparrow.ui.window.NormalWindow;
import net.momirealms.sparrow.ui.window.Window;
import net.momirealms.sparrow.ui.window.WindowSession;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * Pre-compiled declarative menu with shared {@link Structure}, shared static {@link Item}s,
 * optional shared frozen {@link NormalPane}, {@code <lang:key>} localization, animated titles,
 * declarative {@code source:} bulk data pagination, {@code slot-type: virtual-inventory},
 * session-bound reactive {@link Signal}s, and typed/parameterized {@code call:} click dispatch.
 */
public final class CompiledMenu {

    private static final Object EMPTY_SENTINEL = new Object();

    private final MenuSpec spec;
    private final MenuRegistry registry;
    private final Structure sharedStructure;
    private final Pane.Builder<NormalPane, ?> templatePaneBuilder;
    private final @Nullable NormalPane sharedPane;
    private final @Nullable Component staticTitle;
    private final CompiledPlaceholderTemplate[] compiledTitles;
    private final List<MenuAction> openActions;
    private final List<MenuAction> closeActions;
    private final boolean hasDataSources;
    private final boolean hasVirtualInventories;
    private final Map<Character, List<CompiledVariant>> compiledVariantsBySymbol;

    CompiledMenu(MenuSpec spec, MenuRegistry registry) {
        this.spec = Objects.requireNonNull(spec, "spec");
        this.registry = Objects.requireNonNull(registry, "registry");
        if (spec.layout().isEmpty()) {
            throw new IllegalArgumentException("Menu '" + spec.id() + "' has an empty Layout");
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

        boolean foundDataSource = false;
        boolean foundVirtualInv = false;
        Map<Character, List<CompiledVariant>> variantMap = new LinkedHashMap<>();
        for (MenuIconSpec icon : spec.icons().values()) {
            variantMap.put(icon.symbol(), compileVariants(icon));
            if (sharedStructure.contains(String.valueOf(icon.symbol()))) {
                if (icon.isDataSource()) foundDataSource = true;
                if (icon.isVirtualInventory()) foundVirtualInv = true;
            }
        }
        this.hasDataSources = foundDataSource;
        this.hasVirtualInventories = foundVirtualInv;
        this.compiledVariantsBySymbol = variantMap;

        Pane.Builder<NormalPane, ?> builder = Pane.builder(sharedStructure);
        for (Map.Entry<Character, MenuIconSpec> entry : spec.icons().entrySet()) {
            char symbol = entry.getKey();
            if (!sharedStructure.contains(String.valueOf(symbol))) {
                continue;
            }
            MenuIconSpec icon = entry.getValue();
            if (icon.isDataSource() || icon.isVirtualInventory()) {
                continue;
            }
            Pane sharedSubPane = registry.sharedSubPane(spec.id(), symbol);
            if (sharedSubPane != null) {
                builder.addIngredient(symbol, sharedSubPane);
                continue;
            }
            builder.addIngredient(symbol, compileStaticOrSharedIcon(icon, List.of(), List.of(), List.of()));
        }

        for (Map.Entry<Character, Pane> subEntry : registry.sharedSubPanes().entrySet()) {
            char symbol = subEntry.getKey();
            if (!spec.icons().containsKey(symbol) && sharedStructure.contains(String.valueOf(symbol))) {
                builder.addIngredient(symbol, subEntry.getValue());
            }
        }

        this.templatePaneBuilder = builder;
        this.sharedPane = (spec.sharedPane() && !hasDataSources && !hasVirtualInventories)
                ? builder.copy().setFrozen(true).build()
                : null;
    }

    public MenuSpec spec() {
        return spec;
    }

    public Structure structure() {
        return sharedStructure;
    }

    public @Nullable NormalPane sharedPane() {
        return sharedPane;
    }

    public Pane.Builder<NormalPane, ?> copyPaneBuilder() {
        return templatePaneBuilder.copy();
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
            boolean needsPerOpenPane = hasDataSources
                    || hasVirtualInventories
                    || !safeSession.signals().isEmpty()
                    || !safeSession.viewerSignals().isEmpty();

            Pane pane;
            if (!needsPerOpenPane) {
                pane = sharedPane != null ? sharedPane : templatePaneBuilder.copy().setFrozen(true).build();
            } else {
                pane = buildDynamicPane(player, safeSession);
            }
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

    private Pane buildDynamicPane(Player player, MenuSession session) {
        Pane.Builder<NormalPane, ?> pane = Pane.builder(sharedStructure);
        List<Page<?>> openedPages = new ArrayList<>(2);
        List<Signal<?>> pageSignals = new ArrayList<>(4);

        // Pass 1: Bind data sources and virtual inventories first so bound Pages & signals exist
        // when compiling navigation / reactive sibling icons in Pass 2.
        for (Map.Entry<Character, MenuIconSpec> entry : spec.icons().entrySet()) {
            char symbol = entry.getKey();
            if (!sharedStructure.contains(String.valueOf(symbol))) {
                continue;
            }
            MenuIconSpec icon = entry.getValue();
            if (icon.isDataSource()) {
                Page<?> page = bindDataSource(pane, icon, player, session);
                if (page != null) {
                    openedPages.add(page);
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
        for (Map.Entry<Character, MenuIconSpec> entry : spec.icons().entrySet()) {
            char symbol = entry.getKey();
            if (!sharedStructure.contains(String.valueOf(symbol))) {
                continue;
            }
            MenuIconSpec icon = entry.getValue();
            if (icon.isDataSource() || icon.isVirtualInventory()) {
                continue;
            }
            Pane sharedSubPane = registry.sharedSubPane(spec.id(), symbol);
            if (sharedSubPane != null) {
                pane.addIngredient(symbol, sharedSubPane);
                continue;
            }
            pane.addIngredient(symbol, compileStaticOrSharedIcon(icon, sessionSignals, sessionViewerSignals, pageSignals));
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
                return Element.item(buildDataSourceItem(icon, variants, entry, null, null, extraSignals, extraViewerSignals, throttle));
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
                return Element.item(buildDataSourceItem(icon, variants, entry, null, null, extraSignals, extraViewerSignals, throttle));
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
                return Element.item(buildDataSourceItem(icon, variants, entry, null, null, extraSignals, extraViewerSignals, throttle));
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
            @Nullable MenuDataSource.EntryProjector<?> unusedProjector,
            @Nullable Object unusedItem,
            List<Signal<?>> extraSignals,
            List<KeyedSignal<UUID, ?>> extraViewerSignals,
            long throttle
    ) {
        MenuSession entrySession = entry.session();
        ItemBuilder builder = Item.builder()
                .setItemProvider(ctx -> renderEntryStack(iconSpec, variants, entry, ctx.player()));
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
                EntryData fresh = projector.project(click.player(), windowSession, item);
                CompiledVariant active = selectVariant(variants, click.player(), fresh.session());
                if (active != null) {
                    active.dispatchClick(click, fresh.session(), registry);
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
        TagResolver[] merged = mergePlayerResolver(viewer, render.resolvers());
        OfflinePlayer skull = entry.skullOwner() != null ? entry.skullOwner() : viewer;
        UnaryOperator<String> langPre = s -> MenuLocalization.expand(s, viewer, registry);
        return active.template.renderOnto(
                prototype,
                iconSpec.appendLore(),
                skull,
                viewer,
                render.multiLineLore(),
                langPre,
                merged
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
                .setSessionKind(WindowSession.Kind.TREE)
                .setBackOnPlayerClose(spec.backOnClose())
                .setData(safeSession);
        if (!openActions.isEmpty()) {
            builder.addOpenHandler(w -> MenuAction.executeChain(openActions, null, player, safeSession, registry));
        }
        if (!closeActions.isEmpty()) {
            builder.addCloseHandler((w, reason) -> MenuAction.executeChain(closeActions, null, player, safeSession, registry));
        }
        if (titleOverride == null && spec.hasAnimatedTitle()) {
            Plugin plugin = registry.plugin();
            if (plugin != null && plugin.isEnabled()) {
                AtomicReference<ScheduledTask> animTask = new AtomicReference<>();
                AtomicReference<Component> lastRenderedTitle = new AtomicReference<>(title);
                AtomicInteger frame = new AtomicInteger(0);
                long period = Math.max(1L, spec.titleUpdateTicks());
                builder.addOpenHandler(window -> {
                    ScheduledTask task = player.getScheduler().runAtFixedRate(plugin, t -> {
                        if (!player.isOnline()) {
                            t.cancel();
                            return;
                        }
                        try (PlaceholderEvalScope ignored = PlaceholderEvalScope.open()) {
                            int idx = frame.incrementAndGet() % spec.titles().size();
                            Component nextTitle = resolveTitle(player, safeSession, idx);
                            if (!Objects.equals(lastRenderedTitle.getAndSet(nextTitle), nextTitle)) {
                                window.setTitle(nextTitle);
                            }
                        }
                    }, null, period, period);
                    animTask.set(task);
                });
                builder.addCloseHandler((window, reason) -> {
                    ScheduledTask task = animTask.getAndSet(null);
                    if (task != null) {
                        task.cancel();
                    }
                });
            }
        }
        return builder;
    }

    private Component resolveTitle(Player player, MenuSession session, int index) {
        if (staticTitle != null && index == 0) {
            return staticTitle;
        }
        int slot = index % spec.titles().size();
        String raw = spec.titles().get(slot);
        String expanded = MenuLocalization.expand(raw, player, registry);
        TagResolver[] merged = mergePlayerResolver(player, session.resolveResolvers(player));
        if (expanded.equals(raw) && slot < compiledTitles.length) {
            return GuiItems.mmWithCompiled(compiledTitles[slot], player, player, merged);
        }
        return GuiItems.mmWithPlaceholders(player, player, expanded, merged);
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

        List<CompiledVariant> variants = compiledVariantsBySymbol.getOrDefault(iconSpec.symbol(), compileVariants(iconSpec));
        CompiledVariant primary = variants.getLast();

        MenuIconSpec fallbackIcon = iconSpec.emptyIcon() != null ? spec.icon(iconSpec.emptyIcon()) : null;
        CompiledVariant fallbackVariant = fallbackIcon != null ? compileVariant(fallbackIcon) : null;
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
                && !iconSpec.refreshOnClick()) {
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
        TagResolver[] merged = mergePlayerResolver(viewer, render.resolvers());
        UnaryOperator<String> langPre = s -> MenuLocalization.expand(s, viewer, registry);
        return variant.template.render(viewer, render.multiLineLore(), langPre, merged);
    }

    private ItemStack renderExtensionItem(MenuExtensionItem ext, Player viewer, MenuSession session) {
        GuiItemSpec display = ext.displaySupplier().apply(session);
        if (display == null) {
            return ItemStack.empty();
        }
        CompiledItemTemplate template = CompiledItemTemplate.compile(display, Material.STONE);
        MenuSession.ResolvedRender render = session.resolveRender(viewer);
        TagResolver[] merged = mergePlayerResolver(viewer, render.resolvers());
        UnaryOperator<String> langPre = s -> MenuLocalization.expand(s, viewer, registry);
        return template.render(viewer, render.multiLineLore(), langPre, merged);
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

        ItemStack staticStack = (iconSpec.display() != null && MenuIconSpec.isDisplayStatic(iconSpec.display()))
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
