package com.aether.gui.menu;

import com.aether.item.CompiledItemTemplate;
import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.ItemBuilder;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.item.provider.RenderContext;
import net.momirealms.sparrow.ui.state.KeyedSignal;
import net.momirealms.sparrow.ui.state.Signal;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Compiles static, dynamic, periodic, and pinned-extension icon {@link Item}s for a {@link CompiledMenu}.
 */
final class MenuIconBinder {

    private static final int MAX_EXTENSION_TEMPLATE_CACHE = 256;

    private final MenuSpec spec;
    private final MenuRegistry registry;
    private final boolean hasSlotState;
    private final Map<Character, List<CompiledMenuVariant>> compiledVariantsBySymbol;
    private final Map<Character, CompiledMenuVariant> compiledFallbackBySymbol;
    private final Cache<GuiItemSpec, CompiledItemTemplate> extensionTemplateCache =
            Caffeine.newBuilder().maximumSize(MAX_EXTENSION_TEMPLATE_CACHE).build();

    private record PeriodicSnapshot(
            CompiledMenuVariant variant,
            Locale locale,
            CompiledItemTemplate.ExternalSnapshot values,
            ItemStack stack
    ) {}

    MenuIconBinder(
            MenuSpec spec,
            MenuRegistry registry,
            boolean hasSlotState,
            Map<Character, List<CompiledMenuVariant>> compiledVariantsBySymbol,
            Map<Character, CompiledMenuVariant> compiledFallbackBySymbol
    ) {
        this.spec = spec;
        this.registry = registry;
        this.hasSlotState = hasSlotState;
        this.compiledVariantsBySymbol = compiledVariantsBySymbol;
        this.compiledFallbackBySymbol = compiledFallbackBySymbol;
    }

    void clearLocalizedCaches() {
        for (CompiledItemTemplate tpl : extensionTemplateCache.asMap().values()) {
            tpl.clearLocalizedCache();
        }
    }

    Item compileStaticOrSharedIcon(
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

    Item compileScopedIcon(
            MenuIconSpec iconSpec,
            Map<Character, List<CompiledMenuVariant>> variantsLookup,
            Map<Character, CompiledMenuVariant> fallbacksLookup,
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
        if (!hasSlotState && iconSpec.isPureStaticDisplay() && boundSignals.length == 0 && boundViewerSignals.length == 0) {
            return registry.sharedStaticItem(iconSpec.display());
        }

        List<CompiledMenuVariant> compiled = variantsLookup.get(iconSpec.symbol());
        List<CompiledMenuVariant> variants = compiled != null ? compiled : CompiledMenuVariant.compileVariants(iconSpec, registry);
        CompiledMenuVariant primary = variants.getLast();
        CompiledMenuVariant fallbackVariant = fallbacksLookup.get(iconSpec.symbol());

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
                && primary.permission() == null && primary.condition() == MenuCondition.ALWAYS_TRUE
                && MenuIconSpec.isDisplayStatic(primary.display())
                && iconSpec.updateTicks() == 0
                && !iconSpec.refreshOnClick()
                && Bukkit.getServer() != null) {
            ItemStack constant = primary.staticStack() != null
                    ? primary.staticStack()
                    : GuiItems.fromSpec(primary.display(), Material.STONE, null, List.of(), false, null);
            builder.setItemProviderConstant(constant);
        } else {
            builder.setItemProvider(ctx -> CompiledMenuVariant.extractSession(ctx.window).withRenderScope(ctx.player(),
                    () -> registry.withPlaceholders(() -> {
                        Player viewer = ctx.player();
                        MenuSession session = CompiledMenuVariant.extractSession(ctx.window);
                        if (iconSpec.visibleIf() != null && !registry.evaluateCondition(iconSpec.visibleIf(), viewer, session)) {
                            return renderVariantStack(fallbackVariant, viewer, session, ctx);
                        }
                        CompiledMenuVariant active = CompiledMenuVariant.select(registry, variants, viewer, session, ctx.windowSlot, ctx.window);
                        boolean preDiff = iconSpec.updateTicks() > 0 && !hasSlotState && !hasExternalSignals
                                && iconSpec.visibleIf() == null && active != null && active.permission() == null
                                && active.condition() == MenuCondition.ALWAYS_TRUE && variants.size() == 1;
                        return preDiff && !session.hasLiveRenderInputs()
                                ? renderPeriodicStack(active, viewer, session, ctx)
                                : renderVariantStack(active, viewer, session, ctx);
                    })));
        }

        if (iconSpec.updateTicks() > 0) builder.updatePeriodically(iconSpec.updateTicks());
        if (iconSpec.refreshOnClick()) builder.updateOnClick();
        if (boundSignals.length > 0) builder.dependsOn(boundSignals);
        for (KeyedSignal<UUID, ?> ks : boundViewerSignals) builder.dependsOn(ks, ctx -> ctx.player().getUniqueId());
        for (Signal<?> sig : sessionSignals) builder.dependsOn(sig);
        for (KeyedSignal<UUID, ?> ks : sessionViewerSignals) builder.dependsOn(ks, ctx -> ctx.player().getUniqueId());
        if (needsPageSignals) {
            for (Signal<?> sig : pageSignals) builder.dependsOn(sig);
        }

        long throttle = iconSpec.throttleMs() >= 0L ? iconSpec.throttleMs() : spec.minClickDelayMs();
        if (throttle > 0L && iconSpec.hasActions()) {
            builder.addClickGuard(ItemGuards.throttle(throttle));
        }
        if (iconSpec.hasActions() || hasSlotState) {
            builder.addClickHandler(click -> {
                SlotStateController.clearOther(click);
                MenuSession session = CompiledMenuVariant.extractSession(click.window());
                try {
                    if (iconSpec.visibleIf() != null && !registry.evaluateCondition(iconSpec.visibleIf(), click.player(), session)) {
                        return;
                    }
                    CompiledMenuVariant active = CompiledMenuVariant.select(registry, variants, click.player(), session, click.windowSlot(), click.window());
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

    ItemStack renderVariantStack(@Nullable CompiledMenuVariant variant, Player viewer, MenuSession session, RenderContext ctx) {
        if (variant == null || variant.template() == null) return ItemStack.empty();
        if (variant.staticStack() != null) return variant.staticStack();
        MenuSession.ResolvedRender render = session.resolveRender(viewer);
        Locale locale = registry.resolveLocale(viewer);
        return variant.template().renderLocalized(viewer, viewer, locale, render.multiLineLore(),
                registry.langPre(locale), variant.renderResolvers(ctx, render.resolvers(), null));
    }

    ItemStack renderExtensionItem(MenuExtensionItem ext, Player viewer, MenuSession session) {
        GuiItemSpec display = ext.displaySupplier().apply(session);
        if (display == null) return ItemStack.empty();
        CompiledItemTemplate template = extensionTemplateCache.get(display,
                itemSpec -> CompiledItemTemplate.compile(itemSpec, Material.STONE));
        MenuSession.ResolvedRender render = session.resolveRender(viewer);
        Locale locale = registry.resolveLocale(viewer);
        return template.renderLocalized(viewer, viewer, locale, render.multiLineLore(),
                registry.langPre(locale), render.resolvers());
    }

    private ItemStack renderPeriodicStack(CompiledMenuVariant variant, Player viewer, MenuSession session, RenderContext ctx) {
        if (variant.template() == null || variant.staticStack() != null || session == MenuSession.EMPTY) {
            return renderVariantStack(variant, viewer, session, ctx);
        }
        Locale locale = registry.resolveLocale(viewer);
        var lang = registry.langPre(locale);
        var values = variant.template().evaluateExternalSnapshot(viewer, viewer, locale, lang);
        if (values == null) return renderVariantStack(variant, viewer, session, ctx);
        var previous = (PeriodicSnapshot) session.periodicSnapshot(ctx.windowSlot);
        if (previous != null && previous.variant() == variant && Objects.equals(locale, previous.locale())
                && values.sameValues(previous.values())) {
            return previous.stack();
        }
        var render = session.resolveRender(viewer);
        var stack = variant.template().renderFromSnapshot(values, viewer, viewer, lang, render.resolvers());
        session.periodicSnapshot(ctx.windowSlot, new PeriodicSnapshot(variant, locale, values, stack));
        return stack;
    }

    private Item compilePinnedExtensionIcon(
            MenuIconSpec iconSpec,
            @Nullable CompiledMenuVariant fallbackVariant,
            List<Signal<?>> sessionSignals,
            List<KeyedSignal<UUID, ?>> sessionViewerSignals,
            List<Signal<?>> pageSignals
    ) {
        ItemBuilder builder = Item.builder()
                .setItemProvider(ctx -> CompiledMenuVariant.extractSession(ctx.window).withRenderScope(ctx.player(),
                        () -> registry.withPlaceholders(() -> {
                            Player viewer = ctx.player();
                            MenuSession session = CompiledMenuVariant.extractSession(ctx.window);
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
        if (throttle > 0L) builder.addClickGuard(ItemGuards.throttle(throttle));
        builder.addClickHandler(click -> {
            SlotStateController.clearOther(click);
            MenuSession session = CompiledMenuVariant.extractSession(click.window());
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

    private boolean isDialogButton(char symbol) {
        MenuSpec.DialogSpec dialog = spec.dialog();
        return dialog != null && (symbol == dialog.yesIcon() || symbol == dialog.noIcon());
    }

    private static boolean referencesPageOrTab(MenuIconSpec iconSpec) {
        if (containsPageOrTabToken(iconSpec.visibleIf()) || containsPageOrTabToken(iconSpec.condition())) return true;
        if (displayUsesPageOrTab(iconSpec.display())) return true;
        for (MenuIconSpec sub : iconSpec.subIcons()) {
            if (referencesPageOrTab(sub)) return true;
        }
        return false;
    }

    private static boolean displayUsesPageOrTab(@Nullable GuiItemSpec d) {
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
}
