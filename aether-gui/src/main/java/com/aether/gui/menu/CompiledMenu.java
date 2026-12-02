package com.aether.gui.menu;

import com.aether.gui.item.CompiledItemTemplate;
import com.aether.gui.item.GuiItemSpec;
import com.aether.gui.item.GuiItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.ItemBuilder;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.Structure;
import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.Signal;
import java.util.UUID;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Pre-compiled declarative menu with shared {@link Structure}, shared {@link Item} graph,
 * optional shared frozen {@link NormalPane}, O(1) template cloning, and pre-compiled click dispatch.
 */
public final class CompiledMenu {

    private final MenuSpec spec;
    private final MenuRegistry registry;
    private final Structure sharedStructure;
    private final Pane.Builder<NormalPane, ?> templatePaneBuilder;
    private final @Nullable NormalPane sharedPane;
    private final @Nullable Component staticTitle;
    private final List<MenuAction> openActions;
    private final List<MenuAction> closeActions;

    CompiledMenu(MenuSpec spec, MenuRegistry registry) {
        this.spec = Objects.requireNonNull(spec, "spec");
        this.registry = Objects.requireNonNull(registry, "registry");
        if (spec.layout().isEmpty()) {
            throw new IllegalArgumentException("Menu '" + spec.id() + "' has an empty Layout");
        }
        this.sharedStructure = Structure.of(spec.layout().toArray(String[]::new));
        this.staticTitle = (!spec.hasAnimatedTitle() && spec.primaryTitle().indexOf('{') < 0)
                ? GuiItems.mm(spec.primaryTitle())
                : null;
        this.openActions = compileActionList(spec.openActions(), registry);
        this.closeActions = compileActionList(spec.closeActions(), registry);

        Pane.Builder<NormalPane, ?> builder = Pane.builder(sharedStructure);
        for (Map.Entry<Character, MenuIconSpec> entry : spec.icons().entrySet()) {
            char symbol = entry.getKey();
            if (!sharedStructure.contains(String.valueOf(symbol))) {
                continue;
            }
            Pane sharedSubPane = registry.sharedSubPane(symbol);
            if (sharedSubPane != null) {
                builder.addIngredient(symbol, sharedSubPane);
                continue;
            }
            builder.addIngredient(symbol, compileIcon(entry.getValue()));
        }

        for (Map.Entry<Character, Pane> subEntry : registry.sharedSubPanes().entrySet()) {
            char symbol = subEntry.getKey();
            if (!spec.icons().containsKey(symbol) && sharedStructure.contains(String.valueOf(symbol))) {
                builder.addIngredient(symbol, subEntry.getValue());
            }
        }

        this.templatePaneBuilder = builder;
        this.sharedPane = spec.sharedPane() ? builder.copy().setFrozen(true).build() : null;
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
        Pane pane = sharedPane != null ? sharedPane : templatePaneBuilder.copy().setFrozen(true).build();
        buildWindow(pane, player, session).open(player);
    }

    public void navigateFrom(Window currentWindow, Player player, MenuSession session) {
        Pane pane = sharedPane != null ? sharedPane : templatePaneBuilder.copy().setFrozen(true).build();
        currentWindow.navigate(buildWindow(pane, player, session));
    }

    public void openCustomPane(Player player, Pane customPane, MenuSession session) {
        buildWindow(customPane, player, session).open(player);
    }

    private Window.Builder<?, ?> buildWindow(Pane pane, Player player, MenuSession session) {
        MenuSession safeSession = session != null ? session : MenuSession.EMPTY;
        Component title = resolveTitle(player, safeSession);
        Window.Builder<?, ?> builder = Window.builder(pane)
                .setTitle(title)
                .setBackOnPlayerClose(spec.backOnClose())
                .setData(safeSession);
        if (!openActions.isEmpty()) {
            builder.addOpenHandler(w -> MenuAction.executeChain(openActions, null, player, safeSession, registry));
        }
        if (!closeActions.isEmpty()) {
            builder.addCloseHandler((w, reason) -> MenuAction.executeChain(closeActions, null, player, safeSession, registry));
        }
        return builder;
    }

    private Component resolveTitle(Player player, MenuSession session) {
        if (staticTitle != null) {
            return staticTitle;
        }
        TagResolver[] merged = mergePlayerResolver(player, session.resolvers());
        return GuiItems.mm(spec.primaryTitle(), merged);
    }

    private Item compileIcon(MenuIconSpec iconSpec) {
        Signal<?>[] boundSignals = registry.signalsForSymbol(spec.id(), iconSpec.symbol());
        KeyedSignal<UUID, ?>[] boundViewerSignals = registry.viewerSignalsForSymbol(spec.id(), iconSpec.symbol());
        boolean hasSignals = boundSignals.length > 0 || boundViewerSignals.length > 0;
        if (!hasSignals && iconSpec.isPureStaticDisplay()) {
            return registry.sharedStaticItem(iconSpec.display());
        }

        CompiledVariant primary = compileVariant(iconSpec);
        List<CompiledVariant> variants = new ArrayList<>(iconSpec.subIcons().size() + 1);
        for (MenuIconSpec sub : iconSpec.subIcons()) {
            variants.add(compileVariant(sub));
        }
        variants.add(primary);

        ItemBuilder builder = Item.builder();

        if (!hasSignals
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
                CompiledVariant active = selectVariant(variants, viewer, session);
                if (active == null || active.template == null) {
                    return ItemStack.empty();
                }
                if (active.staticStack != null) {
                    return active.staticStack;
                }
                TagResolver[] merged = mergePlayerResolver(viewer, session.resolvers());
                return active.template.render(viewer, merged);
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

        long throttle = iconSpec.throttleMs() >= 0L ? iconSpec.throttleMs() : spec.minClickDelayMs();
        if (throttle > 0L && iconSpec.hasActions()) {
            builder.addClickGuard(ItemGuards.throttle(throttle));
        }

        if (iconSpec.hasActions()) {
            builder.addClickHandler(click -> {
                MenuSession session = extractSession(click.window());
                CompiledVariant active = selectVariant(variants, click.player(), session);
                if (active != null) {
                    active.dispatchClick(click, session, registry);
                }
            });
        }

        return builder.build();
    }

    private CompiledVariant compileVariant(MenuIconSpec iconSpec) {
        MenuCondition cond = MenuCondition.compile(iconSpec.condition(), registry.conditionEvaluators());
        ItemStack staticStack = (iconSpec.display() != null && MenuIconSpec.isDisplayStatic(iconSpec.display()))
                ? GuiItems.fromSpec(iconSpec.display(), Material.STONE, null, List.of(), false, null)
                : null;

        List<MenuAction> allActions = compileActionList(iconSpec.actions().get("all"), registry);
        EnumMap<ClickType, List<MenuAction>> byClick = new EnumMap<>(ClickType.class);
        for (Map.Entry<String, List<String>> e : iconSpec.actions().entrySet()) {
            if ("all".equalsIgnoreCase(e.getKey())) continue;
            List<MenuAction> compiled = compileActionList(e.getValue(), registry);
            if (compiled.isEmpty()) continue;
            for (ClickType ct : mapClickTypes(e.getKey())) {
                byClick.merge(ct, compiled, (a, b) -> {
                    List<MenuAction> merged = new ArrayList<>(a.size() + b.size());
                    merged.addAll(a);
                    merged.addAll(b);
                    return merged;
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

    private static List<ClickType> mapClickTypes(String key) {
        return switch (key.toLowerCase(Locale.ROOT).replace('_', '-')) {
            case "left" -> List.of(ClickType.LEFT);
            case "right" -> List.of(ClickType.RIGHT);
            case "shift-left" -> List.of(ClickType.SHIFT_LEFT);
            case "shift-right" -> List.of(ClickType.SHIFT_RIGHT);
            case "middle" -> List.of(ClickType.MIDDLE);
            case "drop" -> List.of(ClickType.DROP, ClickType.CONTROL_DROP);
            case "offhand", "swap" -> List.of(ClickType.SWAP_OFFHAND);
            case "number", "hotbar" -> List.of(ClickType.NUMBER_KEY);
            case "double" -> List.of(ClickType.DOUBLE_CLICK);
            default -> List.of();
        };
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

    private static TagResolver[] mergePlayerResolver(@Nullable Player player, TagResolver[] extra) {
        if (player == null) {
            return extra;
        }
        TagResolver playerTag = Placeholder.unparsed("player", player.getName());
        if (extra == null || extra.length == 0) {
            return new TagResolver[]{playerTag};
        }
        TagResolver[] merged = new TagResolver[extra.length + 1];
        merged[0] = playerTag;
        System.arraycopy(extra, 0, merged, 1, extra.length);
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
            for (int i = 0, n = allActions.size(); i < n; i++) {
                allActions.get(i).execute(click, session, registry);
            }
            List<MenuAction> specific = byClickType.get(click.clickType());
            if (specific != null) {
                for (int i = 0, n = specific.size(); i < n; i++) {
                    specific.get(i).execute(click, session, registry);
                }
            }
        }
    }
}
