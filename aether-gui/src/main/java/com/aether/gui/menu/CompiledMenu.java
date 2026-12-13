package com.aether.gui.menu;

import com.aether.action.ReactionSpec;
import com.aether.dialog.DialogPresenter;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.aether.gui.window.SparrowWindows;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.PlaceholderEvalScope;
import com.aether.item.CompiledItemTemplate;
import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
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
import net.momirealms.sparrow.ui.pane.page.Tab;
import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.visual.animation.TitleAnimationDefinition;
import net.momirealms.sparrow.ui.window.DispenserWindow;
import net.momirealms.sparrow.ui.window.DropperWindow;
import net.momirealms.sparrow.ui.window.HopperWindow;
import net.momirealms.sparrow.ui.window.NormalWindow;
import net.momirealms.sparrow.ui.window.Window;
import net.momirealms.sparrow.ui.item.provider.RenderContext;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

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
    private final @Nullable Structure sharedStructure;
    private final @Nullable Component staticTitle;
    private final CompiledPlaceholderTemplate[] compiledTitles;
    private final ConcurrentHashMap<Locale, CompiledPlaceholderTemplate[]> localizedTitlesCache = new ConcurrentHashMap<>(4);
    private final Cache<GuiItemSpec, CompiledItemTemplate> extensionTemplateCache =
            Caffeine.newBuilder().maximumSize(MAX_EXTENSION_TEMPLATE_CACHE).build();
    private final com.aether.action.ReactionPlan openActions;
    private final com.aether.action.ReactionPlan closeActions;
    private final List<MenuIconSpec> layoutIcons;
    private final Map<Character, List<CompiledVariant>> compiledVariantsBySymbol;
    private final boolean hasSlotState;
    private final MenuCondition destructiveDialog;
    private final Map<Character, CompiledVariant> compiledFallbackBySymbol;
    private final @Nullable Character backgroundFillerSymbol;
    private final @Nullable GuiItemSpec backgroundFillerSpec;
    private volatile @Nullable ItemStack backgroundFillerStack;
    private final PaneSharingMode sharingMode;
    private final @Nullable NormalPane sharedPane;
    private final Map<String, CompiledLayoutPage> compiledLayouts;
    private final @Nullable Structure multiLayoutShellStructure;

    CompiledMenu(MenuSpec spec, MenuRegistry registry) {
        this.spec = Objects.requireNonNull(spec, "spec");
        this.registry = Objects.requireNonNull(registry, "registry");
        if (!spec.hasValidLayout()) {
            throw new IllegalArgumentException(spec.layoutError());
        }
        boolean pureDialog = spec.renderType() == MenuSpec.RenderType.DIALOG && spec.layouts().isEmpty();
        this.sharedStructure = pureDialog ? null : registry.sharedCache().structure(spec.layout());
        this.staticTitle = (!spec.hasAnimatedTitle() && !GuiItems.containsDynamicToken(spec.primaryTitle()))
                ? GuiItems.mm(spec.primaryTitle())
                : null;
        List<String> rawTitles = spec.titles();
        CompiledPlaceholderTemplate[] preTitles = new CompiledPlaceholderTemplate[rawTitles.size()];
        for (int i = 0; i < rawTitles.size(); i++) {
            preTitles[i] = CompiledPlaceholderTemplate.compile(GuiItems.normalizePlaceholders(rawTitles.get(i)));
        }
        this.compiledTitles = preTitles;
        this.openActions = GuiReactionCompiler.compile(spec.openActions(), registry);
        this.closeActions = GuiReactionCompiler.compile(spec.closeActions(), registry);

        this.destructiveDialog = MenuCondition.compile(
                spec.dialog() != null ? spec.dialog().destructiveIf() : "false", registry.conditionEvaluators());
        this.hasSlotState = spec.icons().values().stream().anyMatch(CompiledMenu::hasSlotState);

        Map<Character, List<CompiledVariant>> variantMap = new LinkedHashMap<>();
        List<MenuIconSpec> usedIcons = new ArrayList<>();
        boolean requiresPerOpenPane = false;
        for (MenuIconSpec icon : spec.icons().values()) {
            if (spec.dialog() != null || !icon.isPureStaticDisplay() || registry.signalsForSymbol(spec.id(), icon.symbol()).length > 0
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

        // Optimize pure-static '#' filler onto Pane.setBackground when all symbols in a layout are mapped
        MenuIconSpec hashIcon = spec.icon('#');
        boolean canUseHashBackground = !hasSlotState && hashIcon != null && hashIcon.isPureStaticDisplay() && spec.hasSymbol('#')
                && registry.signalsForSymbol(spec.id(), '#').length == 0
                && registry.viewerSignalsForSymbol(spec.id(), '#').length == 0
                && registry.sharedSubPane(spec.id(), '#') == null;

        if (spec.isMultiLayout()) {
            requiresPerOpenPane = true;
            Map<String, CompiledLayoutPage> pages = new LinkedHashMap<>();
            for (Map.Entry<String, List<String>> entry : spec.layouts().entrySet()) {
                List<String> rows = entry.getValue();
                Structure struct = registry.sharedCache().structure(rows);
                List<MenuIconSpec> pageIcons = new ArrayList<>();
                for (MenuIconSpec icon : spec.icons().values()) {
                    if (MenuSpec.rowsContainSymbol(rows, icon.symbol())) {
                        pageIcons.add(icon);
                    }
                }
                boolean useBg = canUseHashBackground
                        && MenuSpec.rowsContainSymbol(rows, '#')
                        && allRowsSymbolsMapped(rows, spec, registry);
                pages.put(entry.getKey(), new CompiledLayoutPage(entry.getKey(), rows, struct, List.copyOf(pageIcons), useBg));
            }
            this.compiledLayouts = Map.copyOf(pages);
            int width = spec.type().expectedWidth();
            int rowCount = spec.layout().size();
            String fullRow = "T".repeat(width);
            List<String> shellRows = new ArrayList<>(rowCount);
            for (int r = 0; r < rowCount; r++) {
                shellRows.add(fullRow);
            }
            this.multiLayoutShellStructure = registry.sharedCache().structure(shellRows);
        } else {
            this.compiledLayouts = Map.of();
            this.multiLayoutShellStructure = null;
        }

        if (canUseHashBackground && allRowsSymbolsMapped(spec.layout(), spec, registry)) {
            this.backgroundFillerSymbol = '#';
            this.backgroundFillerSpec = hashIcon.display();
            this.backgroundFillerStack = Bukkit.getServer() != null
                    ? GuiItems.fromSpec(hashIcon.display(), Material.GRAY_STAINED_GLASS_PANE, Component.text(" "), List.of(), false, null)
                    : null;
        } else if (canUseHashBackground && spec.isMultiLayout()) {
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
        if (pureDialog) {
            this.sharingMode = PaneSharingMode.PER_OPEN_PANE;
            this.sharedPane = null;
        } else if (!requiresPerOpenPane) {
            this.sharingMode = PaneSharingMode.SHARED_PANE;
            this.sharedPane = buildSharedNonFrozenPane();
        } else {
            this.sharingMode = PaneSharingMode.PER_OPEN_PANE;
            this.sharedPane = null;
        }
    }

    private static boolean allRowsSymbolsMapped(List<String> rows, MenuSpec spec, MenuRegistry registry) {
        for (String row : rows) {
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
        return fillUnusedSlots(pane.build());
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
        for (CompiledItemTemplate tpl : extensionTemplateCache.asMap().values()) {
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
        openOrNavigateRaw(null, player, null, session, null);
    }

    public void openOrNavigate(@Nullable GuiWindow parent, Player player, MenuSession session) {
        openOrNavigateRaw(GuiWindow.unwrap(parent), player, null, session, null);
    }

    void navigateFrom(Window currentWindow, Player player, MenuSession session) {
        openOrNavigateRaw(currentWindow, player, null, session, null);
    }

    void openOrNavigateRaw(Window parent, Player player, MenuSession session) {
        openOrNavigateRaw(parent, player, null, session, null);
    }

    void openOrNavigateRaw(
            Window parent,
            Player player,
            @Nullable Component titleOverride,
            MenuSession session,
            Consumer<NormalWindow.Builder> customizer
    ) {
        MenuSession safeSession = (session != null ? session : MenuSession.EMPTY).forWindow();
        safeSession.withRenderScope(player, () -> registry.withPlaceholders(() -> {
            if (spec.renderType() == MenuSpec.RenderType.DIALOG) {
                openDialog(parent, player, titleOverride, safeSession);
                return null;
            }
            Pane pane = buildPane(player, safeSession);
            Consumer<NormalWindow.Builder> mergedCustomizer = combineCustomizers(safeSession.windowCustomizer(), customizer);
            openPane(parent, player, pane, titleOverride, safeSession, mergedCustomizer);
            return null;
        }));
    }

    private void openDialog(@Nullable Window parent, Player player, @Nullable Component titleOverride, MenuSession session) {
        MenuSpec.DialogSpec dialog = spec.dialog();
        DialogPresenter adapter = registry.dialogAdapter();
        if (dialog == null || adapter == null || registry.plugin() == null) {
            throw new IllegalStateException("Native dialog is unavailable for menu " + spec.id());
        }
        CompiledVariant yes = selectVariant(compiledVariantsBySymbol.getOrDefault(dialog.yesIcon(), List.of()), player, session, -1, null);
        CompiledVariant no = selectVariant(compiledVariantsBySymbol.getOrDefault(dialog.noIcon(), List.of()), player, session, -1, null);
        if (yes == null || no == null) {
            throw new IllegalStateException("Missing visible confirm or cancel button in " + spec.id());
        }
        Locale locale = registry.resolveLocale(player);
        TagResolver[] resolvers = session.resolveRender(player).resolvers();
        Component title = titleOverride != null ? titleOverride : resolveTitle(player, session, 0);
        Component body = GuiItems.mmWithPlaceholders(player, player, registry.langPre(locale).apply(dialog.body()), resolvers);
        Component yesLabel = dialogLabel(yes, player, locale, resolvers, Component.translatable("gui.yes"));
        Component noLabel = dialogLabel(no, player, locale, resolvers, Component.translatable("gui.cancel"));
        if (dialog.destructiveIf() != null && destructiveDialog.test(player, session)) {
            yesLabel = yesLabel.colorIfAbsent(NamedTextColor.RED);
        }
        MenuSession cancelSession = (parent != null && session.get(MenuSession.BACK_HANDLER) == null)
                ? session.child().attr(MenuSession.BACK_HANDLER, (Runnable) () -> {
                    if (player.isOnline()) parent.open();
                }).build()
                : session;
        AtomicBoolean answered = new AtomicBoolean();
        Runnable cancel = () -> finishDialog(answered, no, player, cancelSession);
        adapter.showConfirm(registry.plugin(), player, title, body, yesLabel, noLabel,
                DialogPresenter.DialogOptions.DEFAULT.withCanCloseWithEscape(false).withOnCancel(cancel),
                () -> finishDialog(answered, yes, player, session));
        GuiReactionCompiler.execute(openActions, null, player, session, registry);
    }

    private Component dialogLabel(CompiledVariant variant, Player player, @Nullable Locale locale,
                                  TagResolver[] resolvers, Component fallback) {
        String raw = variant.display != null ? variant.display.name() : null;
        return raw != null ? GuiItems.mmWithPlaceholders(player, player, registry.langPre(locale).apply(raw), resolvers)
                : fallback;
    }

    private void finishDialog(AtomicBoolean answered, CompiledVariant button,
                              Player player, MenuSession session) {
        if (!answered.compareAndSet(false, true)) return;
        GuiReactionCompiler.execute(closeActions, null, player, session, registry);
        button.dispatch(null, player, session, registry);
    }

    private Pane buildPane(Player player, MenuSession session) {
        if (sharedPane != null && !session.hasPerOpenBindings()) {
            return sharedPane;
        }
        if (spec.isMultiLayout() && !compiledLayouts.isEmpty() && multiLayoutShellStructure != null) {
            String requestedInitial = session.initialLayout();
            String initialLayout = (requestedInitial != null && compiledLayouts.containsKey(requestedInitial))
                    ? requestedInitial
                    : spec.defaultLayout();
            @SuppressWarnings("unchecked")
            Tab<String>[] tabHolder = new Tab[1];
            Map<String, Supplier<? extends Pane>> factories = new LinkedHashMap<>();
            for (Map.Entry<String, CompiledLayoutPage> entry : compiledLayouts.entrySet()) {
                CompiledLayoutPage pageSpec = entry.getValue();
                factories.put(entry.getKey(), () -> buildSingleLayoutPane(
                        pageSpec.id(),
                        pageSpec.rows(),
                        pageSpec.structure(),
                        pageSpec.usedIcons(),
                        pageSpec.useBackgroundFiller(),
                        player,
                        session,
                        tabHolder[0] != null ? tabHolder[0].selected() : null
                ));
            }
            Tab<String> tab = SparrowWindows.lazyTabs(factories, initialLayout);
            tabHolder[0] = tab;
            session.bindTab(null, tab);
            return Pane.builder(multiLayoutShellStructure)
                    .addIngredient('T', tab)
                    .build();
        }
        return buildSingleLayoutPane(
                null, spec.layout(), sharedStructure, layoutIcons,
                backgroundFillerSymbol != null, player, session, null
        );
    }

    private Pane buildSingleLayoutPane(
            @Nullable String layoutId,
            List<String> rows,
            Structure structure,
            List<MenuIconSpec> usedIcons,
            boolean useBackgroundFiller,
            Player player,
            MenuSession session,
            @Nullable Signal<?> tabSelectedSignal
    ) {
        Pane.Builder<NormalPane, ?> pane = Pane.builder(structure);
        if (useBackgroundFiller && backgroundFillerSymbol != null) {
            pane.setBackground(backgroundProvider());
        }
        List<Signal<?>> pageSignals = null;
        if (tabSelectedSignal != null) {
            pageSignals = new ArrayList<>(4);
            pageSignals.add(tabSelectedSignal);
        }

        // Pass 1: Bind data sources and virtual inventories first so bound Pages & signals exist
        // when compiling navigation / reactive sibling icons in Pass 2.
        for (MenuIconSpec icon : usedIcons) {
            char symbol = icon.symbol();
            if (icon.isDataSource()) {
                Page<?> page = bindDataSource(
                        pane, icon, player, session, layoutId,
                        MenuSpec.countSymbolInRows(rows, symbol),
                        compiledVariantsBySymbol, spec.icons()
                );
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
        for (MenuIconSpec icon : usedIcons) {
            char symbol = icon.symbol();
            if (icon.isDataSource() || icon.isVirtualInventory()) {
                continue;
            }
            if (useBackgroundFiller && backgroundFillerSymbol != null && symbol == backgroundFillerSymbol) {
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
            if (!spec.icons().containsKey(symbol) && structure.contains(String.valueOf(symbol))) {
                pane.addIngredient(symbol, subEntry.getValue());
            }
        }

        return fillUnusedSlots(pane.build());
    }

    private NormalPane fillUnusedSlots(NormalPane pane) {
        if (hasSlotState) {
            Item clearState = Item.builder().setItemProviderAsync(Item.EMPTY.getItemProvider())
                    .addClickHandler(click -> SlotStateController.clearOther(click)).build();
            pane.fill(clearState, false);
        }
        return pane;
    }

    @SuppressWarnings("unchecked")
    private <T> @Nullable Page<?> bindDataSource(
            Pane.Builder<NormalPane, ?> pane,
            MenuIconSpec icon,
            Player viewer,
            MenuSession windowSession,
            @Nullable String layoutId,
            int symbolSlotCount,
            Map<Character, List<CompiledVariant>> variantsLookup,
            Map<Character, MenuIconSpec> scopeIcons
    ) {
        if (icon.isExtensionSource()) {
            return bindExtensionDataSource(pane, icon, viewer, windowSession, layoutId, symbolSlotCount, scopeIcons);
        }
        MenuDataSource<T> rawSource = (MenuDataSource<T>) registry.dataSource(icon.source());
        if (rawSource == null) {
            return null;
        }
        int pageSize = Math.max(1, symbolSlotCount);
        List<CompiledVariant> variants = variantsLookup.getOrDefault(icon.symbol(), List.of());
        long throttle = icon.throttleMs() >= 0L ? icon.throttleMs() : spec.minClickDelayMs();
        @Nullable Item emptyItem = buildEmptyItem(icon, viewer, windowSession, scopeIcons, variantsLookup);
        List<Signal<?>> extraSignals = windowSession.signals();
        List<KeyedSignal<UUID, ?>> extraViewerSignals = windowSession.viewerSignals();

        if (rawSource instanceof MenuDataSource.ListSource<T> listSrc) {
            List<T> items = listSrc.loader().apply(viewer, windowSession);
            if (items == null || items.isEmpty()) {
                Page<Item> emptyPage = Page.of(emptyItem != null ? List.of(emptyItem) : List.of(), pageSize);
                bindPageToSession(layoutId, icon, windowSession, emptyPage);
                pane.addIngredient(icon.symbol(), emptyPage);
                return emptyPage;
            }
            Page<T> page = Page.of(items, pageSize);
            bindPageToSession(layoutId, icon, windowSession, page);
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
                bindPageToSession(layoutId, icon, windowSession, emptyPage);
                pane.addIngredient(icon.symbol(), emptyPage);
                return emptyPage;
            }
            Page<T> page = Page.of(items, pageSize);
            bindPageToSession(layoutId, icon, windowSession, page);
            List<KeyedSignal<UUID, ?>> combinedViewerSignals = new ArrayList<>(extraViewerSignals.size() + 1);
            combinedViewerSignals.add(viewerSrc.viewerSignal().unwrap());
            combinedViewerSignals.addAll(extraViewerSignals);
            pane.addIngredient(icon.symbol(), page, item -> {
                Item built = buildLiveViewerDataSourceItem(icon, variants, viewerSrc.projector(), windowSession, item, extraSignals, combinedViewerSignals, throttle);
                return Element.item(built);
            });
            return page;
        }

        if (rawSource instanceof MenuDataSource.SignalSource<T> sigSrc) {
            Signal<List<T>> sourceSignal = sigSrc.signalFactory().apply(viewer, windowSession).unwrap();
            Signal<List<Object>> wrapped = sourceSignal.map(list -> {
                if (list == null || list.isEmpty()) {
                    return emptyItem != null ? List.of(EMPTY_SENTINEL) : List.of();
                }
                return new ArrayList<>(list);
            });
            Page<Object> page = Page.of(wrapped, pageSize);
            bindPageToSession(layoutId, icon, windowSession, page);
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
            bindPageToSession(layoutId, icon, windowSession, page);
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
            MenuSession windowSession,
            @Nullable String layoutId,
            int symbolSlotCount,
            Map<Character, MenuIconSpec> scopeIcons
    ) {
        String rawSrc = icon.source();
        String targetMenu = (rawSrc != null && rawSrc.startsWith("ext:") && rawSrc.length() > 4)
                ? rawSrc.substring(4).trim()
                : spec.id();
        java.util.Set<String> pinnedIds = new java.util.HashSet<>();
        for (MenuIconSpec s : scopeIcons.values()) {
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
        int pageSize = Math.max(1, symbolSlotCount);
        long throttle = icon.throttleMs() >= 0L ? icon.throttleMs() : spec.minClickDelayMs();
        @Nullable Item emptyItem = buildEmptyItem(icon, viewer, windowSession, scopeIcons, compiledVariantsBySymbol);
        if (visible.isEmpty()) {
            Page<Item> emptyPage = Page.of(emptyItem != null ? List.of(emptyItem) : List.of(), pageSize);
            bindPageToSession(layoutId, icon, windowSession, emptyPage);
            pane.addIngredient(icon.symbol(), emptyPage);
            return emptyPage;
        }
        Page<MenuExtensionItem> page = Page.of(visible, pageSize);
        bindPageToSession(layoutId, icon, windowSession, page);
        pane.addIngredient(icon.symbol(), page, ext -> {
            ItemBuilder b = Item.builder()
                    .setItemProvider(ctx -> extractSession(ctx.window).withRenderScope(ctx.player(),
                            () -> registry.withPlaceholders(() -> renderExtensionItem(ext, ctx.player(), windowSession))));
            if (throttle > 0L) {
                b.addClickGuard(ItemGuards.throttle(throttle));
            }
            if (ext.clickHandler() != null) {
                b.addClickHandler(click -> {
                    SlotStateController.clearOther(click);
                    try {
                        ext.clickHandler().accept(
                                new ActionContext(click, click.player(), windowSession, registry, List.of())
                        );
                    } finally {
                        windowSession.invalidateRenderFrame();
                        extractSession(click.window()).invalidateRenderFrame();
                    }
                });
            }
            return Element.item(b.build());
        });
        return page;
    }

    private void bindPageToSession(@Nullable String layoutId, MenuIconSpec icon, MenuSession session, Page<?> page) {
        if (session.initialPage() > 0) {
            int total = Math.max(1, page.count().get());
            page.setPage(Math.min(session.initialPage(), total - 1));
        }
        session.bindPage(layoutId, icon.source(), page);
    }

    private @Nullable Item buildEmptyItem(
            MenuIconSpec listIcon,
            Player viewer,
            MenuSession session,
            Map<Character, MenuIconSpec> scopeIcons,
            Map<Character, List<CompiledVariant>> variantsLookup
    ) {
        Character emptySym = listIcon.emptyIcon();
        if (emptySym == null) {
            return null;
        }
        MenuIconSpec emptySpec = scopeIcons.get(emptySym);
        if (emptySpec == null) {
            return null;
        }
        return compileScopedIcon(emptySpec, variantsLookup, Map.of(), session.signals(), session.viewerSignals(), List.of(), false);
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
                    return extractSession(ctx.window).withRenderScope(ctx.player(), () -> registry.withPlaceholders(() -> {
                        return renderEntryStack(iconSpec, variants, entry, ctx, remembered);
                    }));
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
        if (iconSpec.hasActions() || hasSlotState) {
            builder.addClickHandler(click -> {
                SlotStateController.clearOther(click);
                try {
                    CompiledVariant active = selectVariant(variants, click.player(), entrySession, click.windowSlot(), click.window(), remembered);
                    if (active != null) {
                        active.dispatch(click, click.player(), entrySession, registry);
                    }
                } finally {
                    entrySession.invalidateRenderFrame();
                    extractSession(click.window()).invalidateRenderFrame();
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
                    Object toRemember = fresh.rememberedValue() != null ? fresh.rememberedValue() : (hasSlotState ? item : fresh);
                    ctx.remember(toRemember);
                    return extractSession(ctx.window).withRenderScope(ctx.player(), () -> registry.withPlaceholders(() -> {
                        return renderEntryStack(iconSpec, variants, fresh, ctx, toRemember);
                    }));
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
        if (iconSpec.hasActions() || hasSlotState) {
            builder.addClickHandler(click -> {
                SlotStateController.clearOther(click);
                try {
                    Object remembered = click.window() != null ? click.window().rememberedAt(click.windowSlot()) : null;
                    EntryData resolved = remembered instanceof EntryData ed
                            ? ed
                            : projector.project(click.player(), windowSession, item);
                    CompiledVariant active = selectVariant(variants, click.player(), resolved.session(), click.windowSlot(), click.window(),
                            resolved.rememberedValue() != null ? resolved.rememberedValue() : item);
                    if (active != null) {
                        active.dispatch(click, click.player(), resolved.session(), registry);
                    }
                } finally {
                    windowSession.invalidateRenderFrame();
                    extractSession(click.window()).invalidateRenderFrame();
                }
            });
        }
        return builder.build();
    }

    private ItemStack renderEntryStack(
            MenuIconSpec iconSpec,
            List<CompiledVariant> variants,
            EntryData entry,
            RenderContext ctx,
            @Nullable Object remembered
    ) {
        MenuSession entrySession = entry.session();
        Player viewer = ctx.player();
        CompiledVariant active = selectVariant(variants, viewer, entrySession, ctx.windowSlot, ctx.window, remembered);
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
        return active.template.renderOntoLocalized(
                prototype,
                iconSpec.appendLore(),
                skull,
                viewer,
                locale,
                render.multiLineLore(),
                registry.langPre(locale),
                active.renderResolvers(ctx, render.resolvers(), remembered)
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
        PlaceholderEvalScope.run(() -> {
            Window.Builder<?, ?> builder = buildWindow(pane, player, titleOverride, session);
            if (customizer != null && builder instanceof NormalWindow.Builder normalBuilder) {
                customizer.accept(normalBuilder);
            }
            if (parent != null) {
                parent.navigate(builder);
            } else {
                builder.open(player);
            }
        });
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
        if (hasSlotState) {
            builder.addOutsideClickHandler((window, click) -> {
                SlotStateController state = safeSession.slotState();
                if (state != null) state.clear();
            });
        }
        if (safeSession.outsideClickHandler() != null) {
            builder.addOutsideClickHandler(safeSession.outsideClickHandler());
        }
        if (safeSession.sessionEndHandler() != null) {
            builder.addSessionEndHandler(safeSession.sessionEndHandler());
        }
        if (!openActions.isEmpty()) {
            builder.addOpenHandler(w -> GuiReactionCompiler.execute(openActions, null, player, safeSession, registry));
        }
        builder.addCloseHandler((w, reason) -> {
            SlotStateController state = safeSession.slotState();
            if (state != null) state.dispose();
            if (!closeActions.isEmpty()) {
                GuiReactionCompiler.execute(closeActions, null, player, safeSession, registry);
            }
        });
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
        return compileScopedIcon(
                iconSpec, compiledVariantsBySymbol, compiledFallbackBySymbol,
                sessionSignals, sessionViewerSignals, pageSignals, true
        );
    }

    private Item compileScopedIcon(
            MenuIconSpec iconSpec,
            Map<Character, List<CompiledVariant>> variantsLookup,
            Map<Character, CompiledVariant> fallbacksLookup,
            List<Signal<?>> sessionSignals,
            List<KeyedSignal<UUID, ?>> sessionViewerSignals,
            List<Signal<?>> pageSignals,
            boolean includeRegistrySignals
    ) {
        Signal<?>[] boundSignals = includeRegistrySignals ? registry.signalsForSymbol(spec.id(), iconSpec.symbol()) : new Signal<?>[0];
        @SuppressWarnings("unchecked")
        KeyedSignal<UUID, ?>[] boundViewerSignals = includeRegistrySignals
                ? registry.viewerSignalsForSymbol(spec.id(), iconSpec.symbol())
                : (KeyedSignal<UUID, ?>[]) new KeyedSignal<?, ?>[0];
        boolean pureStatic = iconSpec.isPureStaticDisplay();
        if (!hasSlotState && pureStatic && boundSignals.length == 0 && boundViewerSignals.length == 0) {
            return registry.sharedStaticItem(iconSpec.display());
        }

        List<CompiledVariant> compiled = variantsLookup.get(iconSpec.symbol());
        List<CompiledVariant> variants = compiled != null ? compiled : compileVariants(iconSpec);
        CompiledVariant primary = variants.getLast();

        CompiledVariant fallbackVariant = fallbacksLookup.get(iconSpec.symbol());
        if (iconSpec.isPinnedExtension()) {
            return compilePinnedExtensionIcon(iconSpec, fallbackVariant, sessionSignals, sessionViewerSignals, pageSignals);
        }

        boolean needsPageSignals = !pageSignals.isEmpty() && referencesPageOrTab(iconSpec);
        boolean hasExternalSignals = boundSignals.length > 0 || boundViewerSignals.length > 0
                || !sessionSignals.isEmpty() || !sessionViewerSignals.isEmpty() || needsPageSignals;

        ItemBuilder builder = Item.builder();

        if (!hasExternalSignals
                && iconSpec.visibleIf() == null
                && variants.size() == 1
                && primary.permission == null && primary.condition == MenuCondition.ALWAYS_TRUE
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
                return extractSession(ctx.window).withRenderScope(ctx.player(), () -> registry.withPlaceholders(() -> {
                    Player viewer = ctx.player();
                    MenuSession session = extractSession(ctx.window);
                    if (iconSpec.visibleIf() != null && !registry.evaluateCondition(iconSpec.visibleIf(), viewer, session)) {
                        return renderVariantStack(fallbackVariant, viewer, session, ctx);
                    }
                    CompiledVariant active = selectVariant(variants, viewer, session, ctx.windowSlot, ctx.window);
                    boolean preDiff = iconSpec.updateTicks() > 0 && !hasSlotState && !hasExternalSignals
                            && iconSpec.visibleIf() == null && active != null && active.permission == null
                            && active.condition == MenuCondition.ALWAYS_TRUE && variants.size() == 1;
                    return preDiff && !session.hasLiveRenderInputs()
                            ? renderPeriodicStack(active, viewer, session, ctx)
                            : renderVariantStack(active, viewer, session, ctx);
                }));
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
        if (needsPageSignals) {
            for (Signal<?> sig : pageSignals) {
                builder.dependsOn(sig);
            }
        }

        long throttle = iconSpec.throttleMs() >= 0L ? iconSpec.throttleMs() : spec.minClickDelayMs();
        if (throttle > 0L && iconSpec.hasActions()) {
            builder.addClickGuard(ItemGuards.throttle(throttle));
        }

        if (iconSpec.hasActions() || hasSlotState) {
            builder.addClickHandler(click -> {
                SlotStateController.clearOther(click);
                MenuSession session = extractSession(click.window());
                try {
                    if (iconSpec.visibleIf() != null && !registry.evaluateCondition(iconSpec.visibleIf(), click.player(), session)) {
                        return;
                    }
                    CompiledVariant active = selectVariant(variants, click.player(), session, click.windowSlot(), click.window());
                    if (active != null) {
                        if (isDialogButton(iconSpec.symbol()) && !session.answerDialog()) return;
                        active.dispatch(click, click.player(), session, registry);
                    }
                } finally {
                    session.invalidateRenderFrame();
                }
            });
        }

        return builder.build();
    }

    private static boolean referencesPageOrTab(MenuIconSpec iconSpec) {
        if (containsPageOrTabToken(iconSpec.visibleIf()) || containsPageOrTabToken(iconSpec.condition())) return true;
        if (displayUsesPageOrTab(iconSpec.display())) return true;
        for (MenuIconSpec sub : iconSpec.subIcons()) {
            if (referencesPageOrTab(sub)) return true;
        }
        return false;
    }

    private static boolean displayUsesPageOrTab(@Nullable com.aether.item.GuiItemSpec d) {
        if (d == null) return false;
        if (containsPageOrTabToken(d.name()) || containsPageOrTabToken(d.material()) || containsPageOrTabToken(d.head())) {
            return true;
        }
        for (String line : d.lore()) {
            if (containsPageOrTabToken(line)) return true;
        }
        return false;
    }

    private static boolean containsPageOrTabToken(@Nullable Object s) {
        if (s == null) return false;
        String lower = s.toString().toLowerCase(Locale.ROOT);
        return lower.contains("page") || lower.contains("total") || lower.contains("current")
                || lower.contains("tab") || lower.contains("layout") || lower.contains("<lang:");
    }

    private boolean isDialogButton(char symbol) {
        MenuSpec.DialogSpec dialog = spec.dialog();
        return dialog != null && (symbol == dialog.yesIcon() || symbol == dialog.noIcon());
    }

    private ItemStack renderVariantStack(@Nullable CompiledVariant variant, Player viewer, MenuSession session, RenderContext ctx) {
        if (variant == null || variant.template == null) {
            return ItemStack.empty();
        }
        if (variant.staticStack != null) {
            return variant.staticStack;
        }
        MenuSession.ResolvedRender render = session.resolveRender(viewer);
        Locale locale = registry.resolveLocale(viewer);
        return variant.template.renderLocalized(viewer, viewer, locale, render.multiLineLore(), registry.langPre(locale), variant.renderResolvers(ctx, render.resolvers(), null));
    }

    private record PeriodicSnapshot(CompiledVariant variant, Locale locale,
                                    CompiledItemTemplate.ExternalSnapshot values, ItemStack stack) { }

    private ItemStack renderPeriodicStack(CompiledVariant variant, Player viewer, MenuSession session, RenderContext ctx) {
        if (variant.template == null || variant.staticStack != null || session == MenuSession.EMPTY) {
            return renderVariantStack(variant, viewer, session, ctx);
        }
        Locale locale = registry.resolveLocale(viewer);
        var lang = registry.langPre(locale);
        var values = variant.template.evaluateExternalSnapshot(viewer, viewer, locale, lang);
        if (values == null) {
            return renderVariantStack(variant, viewer, session, ctx);
        }
        var previous = (PeriodicSnapshot) session.periodicSnapshot(ctx.windowSlot);
        if (previous != null && previous.variant() == variant && java.util.Objects.equals(locale, previous.locale())
                && values.sameValues(previous.values())) {
            return previous.stack();
        }
        var render = session.resolveRender(viewer);
        var stack = variant.template.renderFromSnapshot(values, viewer, viewer, lang, render.resolvers());
        session.periodicSnapshot(ctx.windowSlot, new PeriodicSnapshot(variant, locale, values, stack));
        return stack;
    }

    private ItemStack renderExtensionItem(MenuExtensionItem ext, Player viewer, MenuSession session) {
        GuiItemSpec display = ext.displaySupplier().apply(session);
        if (display == null) {
            return ItemStack.empty();
        }
        // P2: Bounded pre-compiled template cache for extension items (0 compile cost on render hot path)
        CompiledItemTemplate template = extensionTemplateCache.get(display,
                itemSpec -> CompiledItemTemplate.compile(itemSpec, Material.STONE));
        MenuSession.ResolvedRender render = session.resolveRender(viewer);
        Locale locale = registry.resolveLocale(viewer);
        return template.renderLocalized(viewer, viewer, locale, render.multiLineLore(), registry.langPre(locale), render.resolvers());
    }

    private Item compilePinnedExtensionIcon(
            MenuIconSpec iconSpec,
            @Nullable CompiledVariant fallbackVariant,
            List<Signal<?>> sessionSignals,
            List<KeyedSignal<UUID, ?>> sessionViewerSignals,
            List<Signal<?>> pageSignals
    ) {
        ItemBuilder builder = Item.builder()
                .setItemProvider(ctx -> extractSession(ctx.window).withRenderScope(ctx.player(), () -> registry.withPlaceholders(() -> {
                    Player viewer = ctx.player();
                    MenuSession session = extractSession(ctx.window);
                    if (iconSpec.visibleIf() != null && !registry.evaluateCondition(iconSpec.visibleIf(), viewer, session)) {
                        return renderVariantStack(fallbackVariant, viewer, session, ctx);
                    }
                    MenuExtensionItem ext = registry.findMenuExtension(spec.id(), iconSpec.extensionRef()).orElse(null);
                    if (ext == null || !ext.isVisible(viewer, session, registry)) {
                        return renderVariantStack(fallbackVariant, viewer, session, ctx);
                    }
                    return renderExtensionItem(ext, viewer, session);
                })));
        for (Signal<?> sig : sessionSignals) builder.dependsOn(sig);
        for (KeyedSignal<UUID, ?> ks : sessionViewerSignals) builder.dependsOn(ks, ctx -> ctx.player().getUniqueId());
        for (Signal<?> sig : pageSignals) builder.dependsOn(sig);
        long throttle = iconSpec.throttleMs() >= 0L ? iconSpec.throttleMs() : spec.minClickDelayMs();
        if (throttle > 0L) {
            builder.addClickGuard(ItemGuards.throttle(throttle));
        }
        builder.addClickHandler(click -> {
            SlotStateController.clearOther(click);
            MenuSession session = extractSession(click.window());
            try {
                if (iconSpec.visibleIf() != null && !registry.evaluateCondition(iconSpec.visibleIf(), click.player(), session)) {
                    return;
                }
                MenuExtensionItem ext = registry.findMenuExtension(spec.id(), iconSpec.extensionRef()).orElse(null);
                if (ext != null && ext.isVisible(click.player(), session, registry) && ext.clickHandler() != null) {
                    ext.clickHandler().accept(new ActionContext(click, click.player(), session, registry, List.of()));
                }
            } finally {
                session.invalidateRenderFrame();
            }
        });
        return builder.build();
    }

    private static boolean hasSlotState(MenuIconSpec icon) {
        return MenuCondition.STATE.matcher(Objects.toString(icon.condition(), "")).find()
                || icon.actions().values().stream().anyMatch(CompiledMenu::hasSlotState)
                || icon.subIcons().stream().anyMatch(CompiledMenu::hasSlotState);
    }

    private static boolean hasSlotState(List<ReactionSpec> reactions) {
        return reactions.stream().anyMatch(reaction -> switch (reaction) {
            case ReactionSpec.ActionLine line -> line.raw().toLowerCase(Locale.ROOT).startsWith("state:");
            case ReactionSpec.WeightedRandom random -> random.entries().stream().anyMatch(entry -> hasSlotState(entry.actions()));
            case ReactionSpec.Targeted target -> hasSlotState(target.actions());
            case ReactionSpec.Conditional branch -> hasSlotState(branch.actions()) || hasSlotState(branch.deny());
        });
    }

    private List<CompiledVariant> compileVariants(MenuIconSpec iconSpec) {
        List<CompiledVariant> variants = new ArrayList<>(iconSpec.subIcons().size() + 1);
        compileVariants(iconSpec, variants);
        return List.copyOf(variants);
    }

    private void compileVariants(MenuIconSpec iconSpec, List<CompiledVariant> variants) {
        for (MenuIconSpec sub : iconSpec.subIcons()) compileVariants(sub, variants);
        variants.add(compileVariant(iconSpec));
    }

    private CompiledVariant compileVariant(MenuIconSpec iconSpec) {
        MenuCondition condition = MenuCondition.compile(iconSpec.condition(), registry.conditionEvaluators());
        String permission = iconSpec.permission();
        GuiItemSpec display = iconSpec.display();
        ItemStack staticStack = (Bukkit.getServer() != null && display != null && MenuIconSpec.isDisplayStatic(display))
                ? GuiItems.fromSpec(display, Material.STONE, null, List.of(), false, null)
                : null;
        boolean stateInDisplay = display != null && ((display.name() != null && MenuCondition.STATE.matcher(display.name()).find())
                || display.lore().stream().anyMatch(line -> MenuCondition.STATE.matcher(line).find()));
        CompiledItemTemplate template = display != null ? CompiledItemTemplate.compile(display, Material.STONE) : null;
        return new CompiledVariant(condition, permission, display, template, staticStack,
                new GuiReactionCompiler.ClickTable(iconSpec.actions(), registry), stateInDisplay);
    }

    private @Nullable CompiledVariant selectVariant(
            List<CompiledVariant> variants, @Nullable Player player, MenuSession session, int slot, @Nullable Window window
    ) {
        return selectVariant(variants, player, session, slot, window, null);
    }

    private @Nullable CompiledVariant selectVariant(
            List<CompiledVariant> variants, @Nullable Player player, MenuSession session, int slot,
            @Nullable Window window, @Nullable Object entry
    ) {
        for (int i = 0, n = variants.size(); i < n; i++) {
            CompiledVariant variant = variants.get(i);
            if (variant.permission != null && !variant.permission.isBlank()
                    && (player == null || !player.hasPermission(variant.permission))) continue;
            SlotStateController state = variant.condition.usesSlotState() ? SlotStateController.fromWindow(window) : null;
            if (state != null && !state.isEntry(slot, entry)) state = null;
            var slotState = state;
            if (registry.withPlaceholders(() -> variant.condition.test(player, session, slot, slotState, null))) return variant;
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

    private record CompiledLayoutPage(
            String id,
            List<String> rows,
            Structure structure,
            List<MenuIconSpec> usedIcons,
            boolean useBackgroundFiller
    ) {
    }

    private record CompiledVariant(
            MenuCondition condition,
            @Nullable String permission,
            @Nullable GuiItemSpec display,
            @Nullable CompiledItemTemplate template,
            @Nullable ItemStack staticStack,
            GuiReactionCompiler.ClickTable plan,
            boolean stateInDisplay
    ) {
        TagResolver[] renderResolvers(RenderContext ctx, TagResolver[] base, @Nullable Object entry) {
            if (!stateInDisplay && !condition.usesSlotState()) return base;
            SlotStateController controller = SlotStateController.fromWindow(ctx.window);
            SlotStateController.State state = controller != null && controller.isEntry(ctx.windowSlot, entry)
                    ? controller.at(ctx.windowSlot) : null;
            TagResolver[] out = Arrays.copyOf(base, base.length + 2);
            out[base.length] = Placeholder.unparsed("state", state != null ? state.name() : "");
            out[base.length + 1] = Placeholder.unparsed("state_seconds", state != null ? Integer.toString(state.seconds()) : "");
            return out;
        }

        void dispatch(@Nullable ItemClick click, Player player, MenuSession session, MenuRegistry registry) {
            if (template != null && template.clickSound() != null) player.playSound(template.clickSound());
            GuiReactionCompiler.execute(plan.actions(click != null ? click.clickType() : ClickType.LEFT), click, player, session, registry);
        }
    }
}
