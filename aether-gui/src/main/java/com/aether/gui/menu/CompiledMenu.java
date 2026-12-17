package com.aether.gui.menu;

import com.aether.gui.window.SparrowWindows;
import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import net.kyori.adventure.text.Component;
import net.momirealms.sparrow.ui.inventory.VirtualInventory;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.provider.ItemProvider;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.Structure;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.pane.page.Tab;
import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.NormalWindow;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Pre-compiled declarative menu coordinator delegating variant compilation to
 * {@link CompiledMenuVariant}, icon compilation to {@link MenuIconBinder}, data-source binding
 * to {@link MenuDataSourceBinder}, and window/dialog rendering to {@link MenuWindowBuilder}.
 */
public final class CompiledMenu {

    public enum PaneSharingMode {
        /** No per-open stateful components: single compile-time non-frozen NormalPane shared by all viewers. */
        SHARED_PANE,
        /** Contains Page/Tab/Scroll/VirtualInventory or per-open signals: lightweight pane built per open. */
        PER_OPEN_PANE
    }

    private record CompiledLayoutPage(
            String id,
            List<String> rows,
            Structure structure,
            List<MenuIconSpec> usedIcons,
            boolean useBackgroundFiller
    ) {}

    private final MenuSpec spec;
    private final MenuRegistry registry;
    private final @Nullable Structure sharedStructure;
    private final List<MenuIconSpec> layoutIcons;
    private final Map<Character, List<CompiledMenuVariant>> compiledVariantsBySymbol;
    private final Map<Character, CompiledMenuVariant> compiledFallbackBySymbol;
    private final boolean hasSlotState;
    private final MenuIconBinder iconBinder;
    private final MenuDataSourceBinder dataSourceBinder;
    private final MenuWindowBuilder windowBuilder;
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
        this.hasSlotState = spec.icons().values().stream().anyMatch(CompiledMenuVariant::hasSlotState);

        Map<Character, List<CompiledMenuVariant>> variantMap = new LinkedHashMap<>();
        List<MenuIconSpec> usedIcons = new ArrayList<>();
        boolean requiresPerOpenPane = false;
        for (MenuIconSpec icon : spec.icons().values()) {
            if (spec.dialog() != null || !icon.isPureStaticDisplay()
                    || registry.signalsForSymbol(spec.id(), icon.symbol()).length > 0
                    || registry.viewerSignalsForSymbol(spec.id(), icon.symbol()).length > 0) {
                variantMap.put(icon.symbol(), CompiledMenuVariant.compileVariants(icon, registry));
            } else if (Bukkit.getServer() != null) {
                registry.sharedStaticItem(icon.display());
            }
            if (spec.hasSymbol(icon.symbol())) {
                usedIcons.add(icon);
                if (icon.isDataSource() || icon.isVirtualInventory()) requiresPerOpenPane = true;
            }
        }
        this.layoutIcons = List.copyOf(usedIcons);
        this.compiledVariantsBySymbol = Map.copyOf(variantMap);

        Map<Character, CompiledMenuVariant> fallbackMap = new LinkedHashMap<>();
        for (MenuIconSpec icon : spec.icons().values()) {
            if (icon.emptyIcon() != null) {
                MenuIconSpec fb = spec.icon(icon.emptyIcon());
                if (fb != null) fallbackMap.put(icon.symbol(), CompiledMenuVariant.compileVariant(fb, registry));
            }
        }
        this.compiledFallbackBySymbol = Map.copyOf(fallbackMap);
        this.iconBinder = new MenuIconBinder(spec, registry, hasSlotState, compiledVariantsBySymbol, compiledFallbackBySymbol);
        this.dataSourceBinder = new MenuDataSourceBinder(spec, registry, hasSlotState, iconBinder, compiledVariantsBySymbol);
        this.windowBuilder = new MenuWindowBuilder(spec, registry, hasSlotState, compiledVariantsBySymbol);

        MenuIconSpec hashIcon = spec.icon('#');
        boolean canUseHashBackground = !hasSlotState && hashIcon != null && hashIcon.isPureStaticDisplay() && spec.hasSymbol('#')
                && registry.signalsForSymbol(spec.id(), '#').length == 0
                && registry.viewerSignalsForSymbol(spec.id(), '#').length == 0;

        if (spec.isMultiLayout()) {
            requiresPerOpenPane = true;
            Map<String, CompiledLayoutPage> pages = new LinkedHashMap<>();
            for (Map.Entry<String, List<String>> entry : spec.layouts().entrySet()) {
                List<String> rows = entry.getValue();
                Structure struct = registry.sharedCache().structure(rows);
                List<MenuIconSpec> pageIcons = spec.icons().values().stream()
                        .filter(ic -> MenuSpec.rowsContainSymbol(rows, ic.symbol())).toList();
                boolean useBg = canUseHashBackground && MenuSpec.rowsContainSymbol(rows, '#')
                        && allRowsSymbolsMapped(rows, spec);
                pages.put(entry.getKey(), new CompiledLayoutPage(entry.getKey(), rows, struct, pageIcons, useBg));
            }
            this.compiledLayouts = Map.copyOf(pages);
            int width = spec.type().expectedWidth();
            String fullRow = "T".repeat(width);
            List<String> shellRows = new ArrayList<>(spec.layout().size());
            for (int r = 0; r < spec.layout().size(); r++) shellRows.add(fullRow);
            this.multiLayoutShellStructure = registry.sharedCache().structure(shellRows);
        } else {
            this.compiledLayouts = Map.of();
            this.multiLayoutShellStructure = null;
        }

        if (canUseHashBackground && (spec.isMultiLayout() || allRowsSymbolsMapped(spec.layout(), spec))) {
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

        if (pureDialog || requiresPerOpenPane) {
            this.sharingMode = PaneSharingMode.PER_OPEN_PANE;
            this.sharedPane = null;
        } else {
            this.sharingMode = PaneSharingMode.SHARED_PANE;
            this.sharedPane = buildSharedNonFrozenPane();
        }
    }

    public PaneSharingMode sharingMode() { return sharingMode; }
    public @Nullable NormalPane sharedPane() { return sharedPane; }
    public MenuSpec spec() { return spec; }
    public Structure structure() { return sharedStructure; }

    public void clearLocalizedCaches() {
        windowBuilder.clearLocalizedCaches();
        iconBinder.clearLocalizedCaches();
        for (List<CompiledMenuVariant> list : compiledVariantsBySymbol.values()) {
            for (CompiledMenuVariant v : list) {
                if (v.template() != null) v.template().clearLocalizedCache();
            }
        }
        for (CompiledMenuVariant fb : compiledFallbackBySymbol.values()) {
            if (fb.template() != null) fb.template().clearLocalizedCache();
        }
    }

    public void open(Player player) { open(player, MenuSession.EMPTY); }
    public void open(Player player, MenuSession session) { openOrNavigateRaw(null, player, null, session, null); }
    public void openOrNavigate(@Nullable GuiWindow parent, Player player, MenuSession session) {
        openOrNavigateRaw(GuiWindow.unwrap(parent), player, null, session, null);
    }

    void openOrNavigateRaw(Window parent, Player player, MenuSession session) {
        openOrNavigateRaw(parent, player, null, session, null);
    }

    void openOrNavigateRaw(
            Window parent, Player player, @Nullable Component titleOverride,
            MenuSession session, Consumer<NormalWindow.Builder> customizer
    ) {
        MenuSession safeSession = (session != null ? session : MenuSession.EMPTY).forWindow();
        safeSession.withRenderScope(player, () -> registry.withPlaceholders(() -> {
            if (spec.renderType() == MenuSpec.RenderType.DIALOG) {
                windowBuilder.openDialog(parent, player, titleOverride, safeSession);
                return null;
            }
            Pane pane = buildPane(player, safeSession);
            Consumer<NormalWindow.Builder> mergedCustomizer = combineCustomizers(safeSession.windowCustomizer(), customizer);
            windowBuilder.openPane(parent, player, pane, titleOverride, safeSession, mergedCustomizer);
            return null;
        }));
    }

    private Pane buildPane(Player player, MenuSession session) {
        if (sharedPane != null && !session.hasPerOpenBindings()) return sharedPane;
        if (spec.isMultiLayout() && !compiledLayouts.isEmpty() && multiLayoutShellStructure != null) {
            String requestedInitial = session.initialLayout();
            String initialLayout = (requestedInitial != null && compiledLayouts.containsKey(requestedInitial))
                    ? requestedInitial : spec.defaultLayout();
            @SuppressWarnings("unchecked")
            Tab<String>[] tabHolder = new Tab[1];
            Map<String, Supplier<? extends Pane>> factories = new LinkedHashMap<>();
            for (Map.Entry<String, CompiledLayoutPage> entry : compiledLayouts.entrySet()) {
                CompiledLayoutPage pageSpec = entry.getValue();
                factories.put(entry.getKey(), () -> buildSingleLayoutPane(
                        pageSpec.id(), pageSpec.rows(), pageSpec.structure(), pageSpec.usedIcons(),
                        pageSpec.useBackgroundFiller(), player, session,
                        tabHolder[0] != null ? tabHolder[0].selected() : null));
            }
            Tab<String> tab = SparrowWindows.lazyTabs(factories, initialLayout);
            tabHolder[0] = tab;
            session.bindTab(null, tab);
            return Pane.builder(multiLayoutShellStructure).addIngredient('T', tab).build();
        }
        return buildSingleLayoutPane(null, spec.layout(), sharedStructure, layoutIcons,
                backgroundFillerSymbol != null, player, session, null);
    }

    private Pane buildSingleLayoutPane(
            @Nullable String layoutId, List<String> rows, Structure structure, List<MenuIconSpec> usedIcons,
            boolean useBackgroundFiller, Player player, MenuSession session, @Nullable Signal<?> tabSelectedSignal
    ) {
        Pane.Builder<NormalPane, ?> pane = Pane.builder(structure);
        if (useBackgroundFiller && backgroundFillerSymbol != null) pane.setBackground(backgroundProvider());
        List<Signal<?>> pageSignals = null;
        if (tabSelectedSignal != null) {
            pageSignals = new ArrayList<>(4);
            pageSignals.add(tabSelectedSignal);
        }
        for (MenuIconSpec icon : usedIcons) {
            char symbol = icon.symbol();
            if (icon.isDataSource()) {
                Page<?> page = dataSourceBinder.bindDataSource(
                        pane, icon, player, session, layoutId,
                        MenuSpec.countSymbolInRows(rows, symbol), spec.icons());
                if (page != null) {
                    if (pageSignals == null) pageSignals = new ArrayList<>(4);
                    pageSignals.add(page.page());
                    pageSignals.add(page.count());
                }
            } else if (icon.isVirtualInventory()) {
                VirtualInventory inv = session.virtualInventory(icon.inventoryId());
                if (inv != null) pane.addIngredient(symbol, inv);
            }
        }

        List<Signal<?>> sessionSignals = session.signals();
        List<KeyedSignal<UUID, ?>> sessionViewerSignals = session.viewerSignals();
        List<Signal<?>> boundPageSignals = pageSignals != null ? pageSignals : List.of();
        for (MenuIconSpec icon : usedIcons) {
            char symbol = icon.symbol();
            if (icon.isDataSource() || icon.isVirtualInventory()) continue;
            if (useBackgroundFiller && backgroundFillerSymbol != null && symbol == backgroundFillerSymbol) continue;
            pane.addIngredient(symbol, iconBinder.compileStaticOrSharedIcon(
                    icon, sessionSignals, sessionViewerSignals, boundPageSignals));
        }
        return fillUnusedSlots(pane.build());
    }

    private NormalPane buildSharedNonFrozenPane() {
        Pane.Builder<NormalPane, ?> pane = Pane.builder(sharedStructure);
        if (backgroundFillerSymbol != null) pane.setBackground(backgroundProvider());
        for (MenuIconSpec icon : layoutIcons) {
            char symbol = icon.symbol();
            if (backgroundFillerSymbol != null && symbol == backgroundFillerSymbol) continue;
            pane.addIngredient(symbol, iconBinder.compileStaticOrSharedIcon(icon, List.of(), List.of(), List.of()));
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

    private ItemProvider backgroundProvider() {
        ItemStack baked = this.backgroundFillerStack;
        if (baked != null) return ItemProvider.constant(baked);
        return ItemProvider.sync(_ -> {
            ItemStack cached = this.backgroundFillerStack;
            if (cached == null) {
                cached = GuiItems.fromSpec(backgroundFillerSpec, Material.GRAY_STAINED_GLASS_PANE,
                        Component.text(" "), List.of(), false, null);
                this.backgroundFillerStack = cached;
            }
            return cached;
        });
    }

    private static boolean allRowsSymbolsMapped(List<String> rows, MenuSpec spec) {
        for (String row : rows) {
            if (row == null) continue;
            for (int i = 0; i < row.length(); i++) {
                if (!spec.icons().containsKey(row.charAt(i))) return false;
            }
        }
        return true;
    }

    private static @Nullable Consumer<NormalWindow.Builder> combineCustomizers(
            @Nullable Consumer<NormalWindow.Builder> first,
            @Nullable Consumer<NormalWindow.Builder> second
    ) {
        if (first == null) return second;
        if (second == null) return first;
        return first.andThen(second);
    }
}
