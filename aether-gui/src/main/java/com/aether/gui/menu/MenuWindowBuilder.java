package com.aether.gui.menu;

import com.aether.action.ReactionPlan;
import com.aether.dialog.DialogPresenter;
import com.aether.item.GuiItems;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.PlaceholderEvalScope;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.visual.animation.TitleAnimationDefinition;
import net.momirealms.sparrow.ui.window.DispenserWindow;
import net.momirealms.sparrow.ui.window.DropperWindow;
import net.momirealms.sparrow.ui.window.HopperWindow;
import net.momirealms.sparrow.ui.window.NormalWindow;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Handles Sparrow {@link Window} assembly, localized title resolution/animation, and native
 * confirmation dialog presentation for a {@link CompiledMenu}.
 */
final class MenuWindowBuilder {

    private static final int MAX_LOCALIZED_TITLE_CACHE = 32;

    private final MenuSpec spec;
    private final MenuRegistry registry;
    private final boolean hasSlotState;
    private final @Nullable Component staticTitle;
    private final CompiledPlaceholderTemplate[] compiledTitles;
    private final ConcurrentHashMap<Locale, CompiledPlaceholderTemplate[]> localizedTitlesCache = new ConcurrentHashMap<>(4);
    private final ReactionPlan openActions;
    private final ReactionPlan closeActions;
    private final MenuCondition destructiveDialog;
    private final Map<Character, List<CompiledMenuVariant>> compiledVariantsBySymbol;

    MenuWindowBuilder(
            MenuSpec spec,
            MenuRegistry registry,
            boolean hasSlotState,
            Map<Character, List<CompiledMenuVariant>> compiledVariantsBySymbol
    ) {
        this.spec = spec;
        this.registry = registry;
        this.hasSlotState = hasSlotState;
        this.compiledVariantsBySymbol = compiledVariantsBySymbol;
        this.staticTitle = (!spec.hasAnimatedTitle() && !GuiItems.containsDynamicToken(spec.primaryTitle()))
                ? GuiItems.mm(spec.primaryTitle()) : null;
        List<String> rawTitles = spec.titles();
        CompiledPlaceholderTemplate[] preTitles = new CompiledPlaceholderTemplate[rawTitles.size()];
        for (int i = 0; i < rawTitles.size(); i++) {
            preTitles[i] = CompiledPlaceholderTemplate.compile(GuiItems.normalizePlaceholders(rawTitles.get(i)));
        }
        this.compiledTitles = preTitles;
        this.openActions = GuiReactionCompiler.compile(spec.openActions(), registry);
        this.closeActions = GuiReactionCompiler.compile(spec.closeActions(), registry);
        this.destructiveDialog = MenuCondition.compile(
                spec.dialog() != null ? spec.dialog().destructiveIf() : "false", registry.actionRegistry());
    }

    void clearLocalizedCaches() {
        localizedTitlesCache.clear();
    }

    void openPane(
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

    void openDialog(@Nullable Window parent, Player player, @Nullable Component titleOverride, MenuSession session) {
        MenuSpec.DialogSpec dialog = spec.dialog();
        DialogPresenter adapter = registry.dialogAdapter();
        if (dialog == null || adapter == null || registry.plugin() == null) {
            throw new IllegalStateException("Native dialog is unavailable for menu " + spec.id());
        }
        CompiledMenuVariant yes = CompiledMenuVariant.select(
                registry, compiledVariantsBySymbol.getOrDefault(dialog.yesIcon(), List.of()), player, session, -1, null);
        CompiledMenuVariant no = CompiledMenuVariant.select(
                registry, compiledVariantsBySymbol.getOrDefault(dialog.noIcon(), List.of()), player, session, -1, null);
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

    private Component dialogLabel(CompiledMenuVariant variant, Player player, @Nullable Locale locale,
                                  TagResolver[] resolvers, Component fallback) {
        String raw = variant.display() != null ? variant.display().name() : null;
        return raw != null ? GuiItems.mmWithPlaceholders(player, player, registry.langPre(locale).apply(raw), resolvers)
                : fallback;
    }

    private void finishDialog(AtomicBoolean answered, CompiledMenuVariant button, Player player, MenuSession session) {
        if (!answered.compareAndSet(false, true)) return;
        GuiReactionCompiler.execute(closeActions, null, player, session, registry);
        button.dispatch(null, player, session, registry);
    }

    private Window.Builder<?, ?> buildWindow(
            Pane pane, Player player, @Nullable Component titleOverride, @Nullable MenuSession session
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
            builder.addOutsideClickHandler((_, _) -> {
                SlotStateController state = safeSession.slotState();
                if (state != null) state.clear();
            });
        }
        if (safeSession.outsideClickHandler() != null) builder.addOutsideClickHandler(safeSession.outsideClickHandler());
        if (safeSession.sessionEndHandler() != null) builder.addSessionEndHandler(safeSession.sessionEndHandler());
        if (!openActions.isEmpty()) {
            builder.addOpenHandler(_ -> GuiReactionCompiler.execute(openActions, null, player, safeSession, registry));
        }
        builder.addCloseHandler((_, _) -> {
            SlotStateController state = safeSession.slotState();
            if (state != null) state.dispose();
            if (!closeActions.isEmpty()) {
                GuiReactionCompiler.execute(closeActions, null, player, safeSession, registry);
            }
        });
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
        if (staticTitle != null && index == 0) return staticTitle;
        int slot = index % spec.titles().size();
        Locale locale = registry.resolveLocale(player);
        TagResolver[] resolvers = session.resolveRender(player).resolvers();
        if (locale != null && registry.messages() != null) {
            CompiledPlaceholderTemplate[] localized = localizedTitlesCache.get(locale);
            if (localized == null) {
                if (localizedTitlesCache.size() >= MAX_LOCALIZED_TITLE_CACHE) localizedTitlesCache.clear();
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
            if (slot < localized.length) return GuiItems.mmWithCompiled(localized[slot], player, player, resolvers);
        }
        if (slot < compiledTitles.length) return GuiItems.mmWithCompiled(compiledTitles[slot], player, player, resolvers);
        return GuiItems.mmWithPlaceholders(player, player, spec.titles().get(slot), resolvers);
    }
}
