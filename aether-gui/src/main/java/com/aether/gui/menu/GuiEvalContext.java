package com.aether.gui.menu;

import com.aether.action.ActionResult;
import com.aether.action.EvalContext;
import com.aether.action.UiActionHost;
import com.aether.item.GuiItems;
import com.aether.runtime.TypedKey;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.PlaceholderEvalScope;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.pane.page.Page;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;

/**
 * Runtime {@link EvalContext} and {@link UiActionHost} binding for GUI reaction plans.
 */
final class GuiEvalContext implements EvalContext, UiActionHost {
    @Nullable ItemClick click;
    final @Nullable Player player;
    final MenuSession session;
    final MenuRegistry registry;

    GuiEvalContext(@Nullable ItemClick click, @Nullable Player player, MenuSession session, MenuRegistry registry) {
        this.click = click;
        this.player = player;
        this.session = session;
        this.registry = registry;
    }

    @Override
    public @Nullable Player player() {
        return player;
    }

    @Override
    public @Nullable Plugin plugin() {
        return registry.plugin();
    }

    @Override
    public @Nullable String variable(String key) {
        return session.findNormalizedConditionValue(key.trim().toLowerCase(Locale.ROOT), player);
    }

    @Override
    public boolean hasContextTag(String tag) {
        String active = session.contextTag();
        return active != null && active.equalsIgnoreCase(tag);
    }

    @Override
    public <T> @Nullable T attachment(TypedKey<T> key) {
        return key == UiActionHost.KEY ? key.type().cast(this) : null;
    }

    @Override
    public String expand(@Nullable String input) {
        if (input == null || input.isEmpty()) return "";
        String text = input;
        if (player != null && text.indexOf('%') >= 0) {
            text = CompiledPlaceholderTemplate.compile(text).evaluatePlain(GuiItems.externalPlaceholderBackend(), player, player);
        }
        if (player != null && text.indexOf('{') >= 0) {
            text = GuiReactionCompiler.expandTokens(text, player, session, false, false);
        }
        return text;
    }

    @Override
    public @Nullable Component renderComponent(String raw) {
        if (player == null || raw == null || raw.isEmpty()) return Component.empty();
        if (!GuiItems.containsDynamicToken(raw)) {
            return GuiItems.mm(raw);
        }
        String expanded = MenuLocalization.expand(raw, player, registry);
        return GuiItems.mmWithPlaceholders(player, player, expanded,
                GuiReactionCompiler.mergePlayer(player, session.resolveResolvers(player)));
    }

    @Override
    public boolean playSound(String rawSpec) {
        if (player == null || rawSpec == null || rawSpec.isBlank()) return true;
        String trimmed = rawSpec.trim();
        if (trimmed.regionMatches(true, 0, "preset:", 0, 7)) {
            String presetKey = trimmed.substring(7).trim();
            if (!presetKey.isEmpty()) registry.playSoundPreset(player, presetKey);
            return true;
        }
        Sound compiled = GuiItems.parseSound(trimmed);
        if (compiled != null) {
            player.playSound(compiled);
        }
        return true;
    }

    @Override
    public ActionResult close() {
        if (click != null) click.window().close();
        return ActionResult.CONTINUE;
    }

    @Override
    public ActionResult back() {
        Runnable back = session.get(MenuSession.BACK_HANDLER);
        if (back != null) {
            back.run();
            return ActionResult.CONTINUE;
        }
        if (click != null) {
            ItemClick currentClick = click;
            click = null;
            return new ActionResult.Pending(
                    currentClick.window().backOrClose().thenApply(_ -> ActionResult.CONTINUE)
            );
        }
        return ActionResult.CONTINUE;
    }

    @Override
    public ActionResult refresh() {
        if (click != null) click.window().notifyUpdate(click.windowSlot());
        return ActionResult.CONTINUE;
    }

    @Override
    public ActionResult open(String payload) {
        List<String> tokens = GuiReactionCompiler.splitTokens(payload);
        if (tokens.isEmpty() || player == null) return ActionResult.SKIPPED;
        String targetMenuId = tokens.getFirst().toLowerCase(Locale.ROOT);
        String handlerKey = "open:" + targetMenuId;
        List<String> args = tokens.subList(1, tokens.size());
        if (targetMenuId.startsWith("dialog:") && registry.plugin() != null) {
            var values = new LinkedHashMap<String, Object>(session.exportVariables(player));
            var expanded = GuiReactionCompiler.expandArguments(args, player, session, registry);
            for (int index = 0; index < expanded.size(); index++) values.put(Integer.toString(index), expanded.get(index));
            Runnable back = click == null ? session.get(MenuSession.BACK_HANDLER) : () -> {
                if (player.isOnline()) click.window().open();
            };
            return com.aether.dialog.ScreenOpener.Registry.forPlugin(registry.plugin())
                    .open(registry.plugin(), player, "dialog", targetMenuId.substring(7), values, back)
                    ? ActionResult.CONTINUE : ActionResult.SKIPPED;
        }
        if (registry.findActionEntryNormalized(handlerKey) != null) {
            List<String> expanded = GuiReactionCompiler.expandArguments(args, player, session, registry);
            return registry.invokeActionNormalized(handlerKey, expanded, click, player, session);
        }
        MenuSession target = PlaceholderEvalScope.call(() -> {
            List<String> expanded = new ArrayList<>(args.size());
            List<String> formatted = new ArrayList<>(args.size());
            for (String arg : args) {
                String localized = MenuLocalization.expand(arg, player, registry);
                expanded.add(GuiReactionCompiler.expandTokens(localized, player, session, true, false));
                formatted.add(GuiReactionCompiler.expandTokens(localized, player, session, true, true));
            }
            return session.child().args(expanded, formatted).build();
        });
        if ("confirm".equals(targetMenuId) && registry.openDialogConfirmationRaw(click != null ? click.window() : null, click, player, target)) {
            return ActionResult.CONTINUE;
        }
        return registry.openOrNavigateRaw(targetMenuId, click != null ? click.window() : null, player, target)
                ? ActionResult.CONTINUE : ActionResult.SKIPPED;
    }

    @Override
    public ActionResult page(String payload) {
        List<String> tokens = GuiReactionCompiler.splitTokens(payload);
        if (tokens.isEmpty()) return ActionResult.SKIPPED;
        String dir = tokens.getFirst().toLowerCase(Locale.ROOT);
        String sourceId = tokens.size() > 1 ? tokens.get(1).toLowerCase(Locale.ROOT) : null;
        int delta = switch (dir) {
            case "prev", "previous", "back" -> -1;
            case "next", "forward" -> 1;
            default -> 0;
        };
        if (delta == 0) {
            return GuiActionTypes.compileTab(payload).execute(this);
        }
        Page<?> page = session.page(sourceId);
        if (page == null) return ActionResult.SKIPPED;
        int cur = page.page().get();
        int total = Math.max(1, page.count().get());
        if ((delta < 0 && cur <= 0) || (delta > 0 && cur + 1 >= total)) {
            return ActionResult.FAIL;
        }
        GuiReactionCompiler.clearState(click);
        page.advance(delta);
        if (delta > 0 && cur + 2 < total) {
            try {
                page.prefetch(cur + 2);
            } catch (Throwable ignored) {}
        }
        return ActionResult.CONTINUE;
    }

    @Override
    public ActionResult call(String payload) {
        List<String> tokens = GuiReactionCompiler.splitTokens(payload);
        if (tokens.isEmpty()) return ActionResult.SKIPPED;
        if (tokens.getFirst().indexOf('{') >= 0) {
            if (player == null) return ActionResult.SKIPPED;
            List<String> expanded = GuiReactionCompiler.splitTokens(
                    GuiReactionCompiler.expandTokens(tokens.getFirst(), player, session, true, false));
            if (expanded.isEmpty()) return ActionResult.SKIPPED;
            List<String> args = new ArrayList<>(expanded.subList(1, expanded.size()));
            args.addAll(GuiReactionCompiler.expandArguments(tokens.subList(1, tokens.size()), player, session, registry));
            return registry.invokeActionNormalized(expanded.getFirst().toLowerCase(Locale.ROOT), args, click, player, session);
        }
        String actionId = tokens.getFirst().toLowerCase(Locale.ROOT);
        List<String> args = List.copyOf(tokens.subList(1, tokens.size()));
        boolean dynamic = args.stream().anyMatch(arg -> arg.indexOf('{') >= 0 || MenuLocalization.containsLangToken(arg));
        return registry.invokeActionNormalized(actionId,
                dynamic && player != null ? GuiReactionCompiler.expandArguments(args, player, session, registry) : args,
                click, player, session);
    }

    @Override
    public void scheduleReactionContinuation(long ticks, Runnable resume) {
        Plugin plugin = registry.plugin();
        if (player != null && plugin != null && plugin.isEnabled()) {
            ItemClick capturedClick = this.click;
            player.getScheduler().runDelayed(plugin, _ -> {
                if (capturedClick == null || capturedClick.window().isOpen()) {
                    try {
                        registry.withPlaceholders(() -> {
                            resume.run();
                            return null;
                        });
                    } finally {
                        session.invalidateRenderFrame();
                    }
                }
            }, null, Math.max(1L, ticks));
        }
    }

    @Override
    public void onDeferredReactionComplete(ActionResult result) {
        session.invalidateRenderFrame();
    }
}
