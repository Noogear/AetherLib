package com.aether.gui.menu;

import com.aether.action.Action;
import com.aether.action.ActionKeys;
import com.aether.action.ActionRegistry;
import com.aether.action.ActionResult;
import com.aether.action.ActionType;
import com.aether.action.meta.ActionRole;
import com.aether.action.meta.ParamSpec;
import net.momirealms.sparrow.ui.pane.page.Tab;

import java.util.List;
import java.util.Locale;

final class GuiActionTypes {
    static final String NAMESPACE = "aether_gui";

    private GuiActionTypes() {}

    static void registerAll(ActionRegistry registry) {
        registry.registerIdempotent(ActionType.ui(ActionKeys.of(NAMESPACE, "tab"), GuiActionTypes::compileTab,
                ParamSpec.string("target", true)));
        registry.registerIdempotent(ActionType.state(ActionKeys.of(NAMESPACE, "state"), GuiActionTypes::compileState,
                ParamSpec.string("name", true),
                ParamSpec.string("timeout", false)));
        registry.registerIdempotent(ActionType.noArg(ActionKeys.of(NAMESPACE, "clear_state"), ActionRole.STATE, ctx -> {
            if (ctx instanceof GuiReactionCompiler.GuiEvalContext gui) {
                GuiReactionCompiler.clearState(gui.click);
            }
            return ActionResult.CONTINUE;
        }));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static Action compileTab(String payload) {
        List<String> tokens = GuiReactionCompiler.splitTokens(payload);
        if (tokens.isEmpty()) return Action.NOOP;
        String tabId = tokens.size() > 1 ? tokens.get(0) : null;
        String targetKey = tokens.size() > 1 ? tokens.get(1) : tokens.get(0);
        return ctx -> {
            if (!(ctx instanceof GuiReactionCompiler.GuiEvalContext gui)) return ActionResult.SKIPPED;
            Tab raw = gui.session.tab(tabId);
            if (raw == null) return ActionResult.SKIPPED;
            Object cur = raw.selected().get();
            GuiReactionCompiler.clearState(gui.click);
            if (cur instanceof Enum<?> enumVal) {
                for (Enum<?> c : enumVal.getDeclaringClass().getEnumConstants()) {
                    if (c.name().equalsIgnoreCase(targetKey)) {
                        raw.select(c);
                        return ActionResult.CONTINUE;
                    }
                }
                return ActionResult.FAIL;
            }
            raw.select(targetKey.trim().toLowerCase(Locale.ROOT));
            return ActionResult.CONTINUE;
        };
    }

    private static Action compileState(String payload) {
        List<String> tokens = GuiReactionCompiler.splitTokens(payload);
        if (tokens.isEmpty() || tokens.size() > 2 || tokens.getFirst().isBlank()) return Action.NOOP;
        String name = tokens.getFirst();
        int timeout = -1;
        if (tokens.size() == 2) {
            try {
                timeout = "persist".equalsIgnoreCase(tokens.get(1)) ? 0 : Integer.parseInt(tokens.get(1));
                if (timeout < 0) return Action.NOOP;
            } catch (NumberFormatException ignored) {
                return Action.NOOP;
            }
        }
        int seconds = timeout;
        return ctx -> {
            if (!(ctx instanceof GuiReactionCompiler.GuiEvalContext gui) || gui.click == null
                    || gui.click.window() == null || !gui.click.window().isOpen()) {
                return ActionResult.SKIPPED;
            }
            var window = gui.click.window();
            MenuSession owner = window.data(MenuSession.class);
            if (owner == null || window.frozenAt(gui.click.windowSlot())) return ActionResult.SKIPPED;
            int ttl = seconds < 0 ? gui.registry.promptTheme().defaultSlotStateTimeoutSeconds() : seconds;
            return owner.slotState(window, gui.registry.plugin()).set(gui.click.windowSlot(), name, ttl,
                    window.rememberedAt(gui.click.windowSlot()))
                    ? ActionResult.CONTINUE : ActionResult.SKIPPED;
        };
    }
}
