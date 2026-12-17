package com.aether.gui.menu;

import com.aether.item.GuiItems;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.ItemBuilder;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.item.provider.RenderContext;
import net.momirealms.sparrow.ui.pane.Element;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.Signal;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Binds paginated list, signal, viewer-reactive, async, and extension {@link MenuDataSource}s
 * onto Sparrow {@link Pane} builders for {@link CompiledMenu}.
 */
final class MenuDataSourceBinder {

    private static final Object EMPTY_SENTINEL = new Object();

    private final MenuSpec spec;
    private final MenuRegistry registry;
    private final boolean hasSlotState;
    private final MenuIconBinder iconBinder;
    private final Map<Character, List<CompiledMenuVariant>> compiledVariantsBySymbol;

    MenuDataSourceBinder(
            MenuSpec spec,
            MenuRegistry registry,
            boolean hasSlotState,
            MenuIconBinder iconBinder,
            Map<Character, List<CompiledMenuVariant>> compiledVariantsBySymbol
    ) {
        this.spec = spec;
        this.registry = registry;
        this.hasSlotState = hasSlotState;
        this.iconBinder = iconBinder;
        this.compiledVariantsBySymbol = compiledVariantsBySymbol;
    }

    @SuppressWarnings("unchecked")
    <T> @Nullable Page<?> bindDataSource(
            Pane.Builder<NormalPane, ?> pane,
            MenuIconSpec icon,
            Player viewer,
            MenuSession windowSession,
            @Nullable String layoutId,
            int symbolSlotCount,
            Map<Character, MenuIconSpec> scopeIcons
    ) {
        if (icon.isExtensionSource()) {
            return bindExtensionDataSource(pane, icon, viewer, windowSession, layoutId, symbolSlotCount, scopeIcons);
        }
        MenuDataSource<T> rawSource = (MenuDataSource<T>) registry.dataSource(icon.source());
        if (rawSource == null) return null;
        int pageSize = Math.max(1, symbolSlotCount);
        List<CompiledMenuVariant> variants = compiledVariantsBySymbol.getOrDefault(icon.symbol(), List.of());
        long throttle = icon.throttleMs() >= 0L ? icon.throttleMs() : spec.minClickDelayMs();
        @Nullable Item emptyItem = buildEmptyItem(icon, windowSession, scopeIcons);
        List<Signal<?>> extraSignals = windowSession.signals();
        List<KeyedSignal<UUID, ?>> extraViewerSignals = windowSession.viewerSignals();

        if (rawSource instanceof MenuDataSource.ListSource<T> listSrc) {
            return bindListSource(pane, icon, viewer, windowSession, layoutId, pageSize, variants, throttle,
                    emptyItem, extraSignals, extraViewerSignals, listSrc);
        }
        if (rawSource instanceof MenuDataSource.ViewerReactiveSource<T> viewerSrc) {
            return bindViewerReactiveSource(pane, icon, viewer, windowSession, layoutId, pageSize, variants, throttle,
                    emptyItem, extraSignals, extraViewerSignals, viewerSrc);
        }
        if (rawSource instanceof MenuDataSource.SignalSource<T> sigSrc) {
            return bindSignalSource(pane, icon, viewer, windowSession, layoutId, pageSize, variants, throttle,
                    emptyItem, extraSignals, extraViewerSignals, sigSrc);
        }
        if (rawSource instanceof MenuDataSource.AsyncSource<T> asyncSrc) {
            return bindAsyncSource(pane, icon, viewer, windowSession, layoutId, pageSize, variants, throttle,
                    emptyItem, extraSignals, extraViewerSignals, asyncSrc);
        }
        return null;
    }

    private <T> Page<?> bindListSource(
            Pane.Builder<NormalPane, ?> pane, MenuIconSpec icon, Player viewer, MenuSession windowSession,
            @Nullable String layoutId, int pageSize, List<CompiledMenuVariant> variants, long throttle,
            @Nullable Item emptyItem, List<Signal<?>> extraSignals, List<KeyedSignal<UUID, ?>> extraViewerSignals,
            MenuDataSource.ListSource<T> listSrc
    ) {
        List<T> items = listSrc.loader().apply(viewer, windowSession);
        if (items == null || items.isEmpty()) {
            return bindEmptyPage(pane, icon, windowSession, layoutId, pageSize, emptyItem);
        }
        Page<T> page = Page.of(items, pageSize);
        bindPageToSession(layoutId, icon, windowSession, page);
        pane.addIngredient(icon.symbol(), page, item -> {
            EntryData entry = listSrc.projector().project(viewer, windowSession, item);
            return Element.item(buildDataSourceItem(icon, variants, entry, item, extraSignals, extraViewerSignals, throttle));
        });
        return page;
    }

    private <T> Page<?> bindViewerReactiveSource(
            Pane.Builder<NormalPane, ?> pane, MenuIconSpec icon, Player viewer, MenuSession windowSession,
            @Nullable String layoutId, int pageSize, List<CompiledMenuVariant> variants, long throttle,
            @Nullable Item emptyItem, List<Signal<?>> extraSignals, List<KeyedSignal<UUID, ?>> extraViewerSignals,
            MenuDataSource.ViewerReactiveSource<T> viewerSrc
    ) {
        List<T> items = viewerSrc.loader().apply(viewer, windowSession);
        if (items == null || items.isEmpty()) {
            return bindEmptyPage(pane, icon, windowSession, layoutId, pageSize, emptyItem);
        }
        Page<T> page = Page.of(items, pageSize);
        bindPageToSession(layoutId, icon, windowSession, page);
        List<KeyedSignal<UUID, ?>> combined = new ArrayList<>(extraViewerSignals.size() + 1);
        combined.add(viewerSrc.viewerSignal().unwrap());
        combined.addAll(extraViewerSignals);
        pane.addIngredient(icon.symbol(), page, item -> Element.item(
                buildLiveViewerDataSourceItem(icon, variants, viewerSrc.projector(), windowSession, item, extraSignals, combined, throttle)));
        return page;
    }

    @SuppressWarnings("unchecked")
    private <T> Page<?> bindSignalSource(
            Pane.Builder<NormalPane, ?> pane, MenuIconSpec icon, Player viewer, MenuSession windowSession,
            @Nullable String layoutId, int pageSize, List<CompiledMenuVariant> variants, long throttle,
            @Nullable Item emptyItem, List<Signal<?>> extraSignals, List<KeyedSignal<UUID, ?>> extraViewerSignals,
            MenuDataSource.SignalSource<T> sigSrc
    ) {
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
            if (rawObj == EMPTY_SENTINEL) return Element.item(emptyItem != null ? emptyItem : Item.EMPTY);
            T typed = (T) rawObj;
            EntryData entry = sigSrc.projector().project(viewer, windowSession, typed);
            return Element.item(buildDataSourceItem(icon, variants, entry, typed, extraSignals, extraViewerSignals, throttle));
        });
        return page;
    }

    @SuppressWarnings("unchecked")
    private <T> Page<?> bindAsyncSource(
            Pane.Builder<NormalPane, ?> pane, MenuIconSpec icon, Player viewer, MenuSession windowSession,
            @Nullable String layoutId, int pageSize, List<CompiledMenuVariant> variants, long throttle,
            @Nullable Item emptyItem, List<Signal<?>> extraSignals, List<KeyedSignal<UUID, ?>> extraViewerSignals,
            MenuDataSource.AsyncSource<T> asyncSrc
    ) {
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
            if (rawObj == EMPTY_SENTINEL) return Element.item(emptyItem != null ? emptyItem : Item.EMPTY);
            T item = (T) rawObj;
            EntryData entry = asyncSrc.projector().project(viewer, windowSession, item);
            return Element.item(buildDataSourceItem(icon, variants, entry, item, extraSignals, extraViewerSignals, throttle));
        });
        return page;
    }

    private Page<?> bindExtensionDataSource(
            Pane.Builder<NormalPane, ?> pane, MenuIconSpec icon, Player viewer, MenuSession windowSession,
            @Nullable String layoutId, int symbolSlotCount, Map<Character, MenuIconSpec> scopeIcons
    ) {
        String rawSrc = icon.source();
        String targetMenu = (rawSrc != null && rawSrc.startsWith("ext:") && rawSrc.length() > 4)
                ? rawSrc.substring(4).trim() : spec.id();
        Set<String> pinnedIds = new HashSet<>();
        for (MenuIconSpec s : scopeIcons.values()) {
            if (s.isPinnedExtension()) pinnedIds.add(s.extensionRef());
        }
        List<MenuExtensionItem> visible = new ArrayList<>();
        for (MenuExtensionItem ext : registry.menuExtensions(targetMenu)) {
            if (!pinnedIds.contains(ext.id()) && ext.isVisible(viewer, windowSession, registry)) visible.add(ext);
        }
        int pageSize = Math.max(1, symbolSlotCount);
        long throttle = icon.throttleMs() >= 0L ? icon.throttleMs() : spec.minClickDelayMs();
        @Nullable Item emptyItem = buildEmptyItem(icon, windowSession, scopeIcons);
        if (visible.isEmpty()) {
            return bindEmptyPage(pane, icon, windowSession, layoutId, pageSize, emptyItem);
        }
        Page<MenuExtensionItem> page = Page.of(visible, pageSize);
        bindPageToSession(layoutId, icon, windowSession, page);
        pane.addIngredient(icon.symbol(), page, ext -> {
            ItemBuilder b = Item.builder()
                    .setItemProvider(ctx -> CompiledMenuVariant.extractSession(ctx.window).withRenderScope(ctx.player(),
                            () -> registry.withPlaceholders(() -> iconBinder.renderExtensionItem(ext, ctx.player(), windowSession))));
            if (throttle > 0L) b.addClickGuard(ItemGuards.throttle(throttle));
            if (ext.clickHandler() != null) {
                b.addClickHandler(click -> {
                    SlotStateController.clearOther(click);
                    try {
                        ext.clickHandler().accept(new ActionContext(click, click.player(), windowSession, registry, List.of()));
                    } finally {
                        windowSession.invalidateRenderFrame();
                        CompiledMenuVariant.extractSession(click.window()).invalidateRenderFrame();
                    }
                });
            }
            return Element.item(b.build());
        });
        return page;
    }

    private Page<Item> bindEmptyPage(
            Pane.Builder<NormalPane, ?> pane, MenuIconSpec icon, MenuSession session,
            @Nullable String layoutId, int pageSize, @Nullable Item emptyItem
    ) {
        Page<Item> emptyPage = Page.of(emptyItem != null ? List.of(emptyItem) : List.of(), pageSize);
        bindPageToSession(layoutId, icon, session, emptyPage);
        pane.addIngredient(icon.symbol(), emptyPage);
        return emptyPage;
    }

    private void bindPageToSession(@Nullable String layoutId, MenuIconSpec icon, MenuSession session, Page<?> page) {
        if (session.initialPage() > 0) {
            int total = Math.max(1, page.count().get());
            page.setPage(Math.min(session.initialPage(), total - 1));
        }
        session.bindPage(layoutId, icon.source(), page);
    }

    private @Nullable Item buildEmptyItem(MenuIconSpec listIcon, MenuSession session, Map<Character, MenuIconSpec> scopeIcons) {
        Character emptySym = listIcon.emptyIcon();
        if (emptySym == null) return null;
        MenuIconSpec emptySpec = scopeIcons.get(emptySym);
        if (emptySpec == null) return null;
        return iconBinder.compileScopedIcon(emptySpec, compiledVariantsBySymbol, Map.of(),
                session.signals(), session.viewerSignals(), List.of(), false);
    }

    private Item buildDataSourceItem(
            MenuIconSpec iconSpec, List<CompiledMenuVariant> variants, EntryData entry, @Nullable Object rawItem,
            List<Signal<?>> extraSignals, List<KeyedSignal<UUID, ?>> extraViewerSignals, long throttle
    ) {
        MenuSession entrySession = entry.session();
        Object remembered = entry.rememberedValue() != null ? entry.rememberedValue() : rawItem;
        ItemBuilder builder = Item.builder()
                .setItemProvider(ctx -> {
                    if (remembered != null) ctx.remember(remembered);
                    return CompiledMenuVariant.extractSession(ctx.window).withRenderScope(ctx.player(),
                            () -> registry.withPlaceholders(() -> renderEntryStack(iconSpec, variants, entry, ctx, remembered)));
                });
        for (Signal<?> sig : extraSignals) builder.dependsOn(sig);
        for (KeyedSignal<UUID, ?> ks : extraViewerSignals) builder.dependsOn(ks, ctx -> ctx.player().getUniqueId());
        if (throttle > 0L && iconSpec.hasActions()) builder.addClickGuard(ItemGuards.throttle(throttle));
        if (iconSpec.hasActions() || hasSlotState) {
            builder.addClickHandler(click -> {
                SlotStateController.clearOther(click);
                try {
                    CompiledMenuVariant active = CompiledMenuVariant.select(
                            registry, variants, click.player(), entrySession, click.windowSlot(), click.window(), remembered);
                    if (active != null) active.dispatch(click, click.player(), entrySession, registry);
                } finally {
                    entrySession.invalidateRenderFrame();
                    CompiledMenuVariant.extractSession(click.window()).invalidateRenderFrame();
                }
            });
        }
        return builder.build();
    }

    private <T> Item buildLiveViewerDataSourceItem(
            MenuIconSpec iconSpec, List<CompiledMenuVariant> variants, MenuDataSource.EntryProjector<T> projector,
            MenuSession windowSession, T item, List<Signal<?>> extraSignals,
            List<KeyedSignal<UUID, ?>> viewerSignals, long throttle
    ) {
        ItemBuilder builder = Item.builder()
                .setItemProvider(ctx -> {
                    EntryData fresh = projector.project(ctx.player(), windowSession, item);
                    Object toRemember = fresh.rememberedValue() != null ? fresh.rememberedValue() : (hasSlotState ? item : fresh);
                    ctx.remember(toRemember);
                    return CompiledMenuVariant.extractSession(ctx.window).withRenderScope(ctx.player(),
                            () -> registry.withPlaceholders(() -> renderEntryStack(iconSpec, variants, fresh, ctx, toRemember)));
                });
        for (Signal<?> sig : extraSignals) builder.dependsOn(sig);
        for (KeyedSignal<UUID, ?> ks : viewerSignals) builder.dependsOn(ks, ctx -> ctx.player().getUniqueId());
        if (throttle > 0L && iconSpec.hasActions()) builder.addClickGuard(ItemGuards.throttle(throttle));
        if (iconSpec.hasActions() || hasSlotState) {
            builder.addClickHandler(click -> {
                SlotStateController.clearOther(click);
                try {
                    Object remembered = click.window() != null ? click.window().rememberedAt(click.windowSlot()) : null;
                    EntryData resolved = remembered instanceof EntryData ed
                            ? ed : projector.project(click.player(), windowSession, item);
                    CompiledMenuVariant active = CompiledMenuVariant.select(
                            registry, variants, click.player(), resolved.session(), click.windowSlot(), click.window(),
                            resolved.rememberedValue() != null ? resolved.rememberedValue() : item);
                    if (active != null) active.dispatch(click, click.player(), resolved.session(), registry);
                } finally {
                    windowSession.invalidateRenderFrame();
                    CompiledMenuVariant.extractSession(click.window()).invalidateRenderFrame();
                }
            });
        }
        return builder.build();
    }

    private ItemStack renderEntryStack(
            MenuIconSpec iconSpec, List<CompiledMenuVariant> variants, EntryData entry,
            RenderContext ctx, @Nullable Object remembered
    ) {
        MenuSession entrySession = entry.session();
        Player viewer = ctx.player();
        CompiledMenuVariant active = CompiledMenuVariant.select(registry, variants, viewer, entrySession, ctx.windowSlot, ctx.window, remembered);
        if (active == null) return ItemStack.empty();
        ItemStack prototype = entry.prototype();
        if (prototype == null && entry.iconOverride() != null && !entry.iconOverride().isBlank()) {
            prototype = GuiItems.iconButton(entry.iconOverride(), Material.STONE, null, List.of(), false);
        }
        if (active.template() == null) return prototype != null ? prototype.clone() : ItemStack.empty();
        MenuSession.ResolvedRender render = entrySession.resolveRender(viewer);
        OfflinePlayer skull = entry.skullOwner() != null ? entry.skullOwner() : viewer;
        Locale locale = registry.resolveLocale(viewer);
        return active.template().renderOntoLocalized(
                prototype, iconSpec.appendLore(), skull, viewer, locale,
                render.multiLineLore(), registry.langPre(locale),
                active.renderResolvers(ctx, render.resolvers(), remembered)
        );
    }
}
