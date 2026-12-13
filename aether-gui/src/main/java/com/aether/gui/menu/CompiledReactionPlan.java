package com.aether.gui.menu;

import com.aether.action.Action;
import com.aether.action.ConditionExpr;
import com.aether.action.EvalContext;
import com.aether.action.ReactionPlan;
import com.aether.action.ReactionSpec;
import com.aether.action.TargetResolver;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Click-indexed GUI reaction table compiled directly onto {@code aether-action}'s unified
 * {@link ReactionPlan} bytecode engine (zero duplicate VM or continuation stack).
 */
final class CompiledReactionPlan {

    private static final ClickType[] CLICKS = ClickType.values();
    private final ReactionPlan all;
    private final ReactionPlan[] byClick = new ReactionPlan[CLICKS.length];

    CompiledReactionPlan(Map<String, List<ReactionSpec>> actions, MenuRegistry registry) {
        List<ReactionSpec> common = new ArrayList<>();
        Map<ClickType, List<ReactionSpec>> specific = new EnumMap<>(ClickType.class);
        actions.forEach((key, reactions) -> {
            if ("all".equalsIgnoreCase(key)) {
                common.addAll(reactions);
            } else {
                for (ClickType type : MenuAction.mapClickTypes(key)) {
                    specific.computeIfAbsent(type, unused -> new ArrayList<>()).addAll(reactions);
                }
            }
        });
        ReactionPlan.Compiler compiler = guiCompiler(registry);
        all = ReactionPlan.compile(common, compiler);
        for (ClickType type : CLICKS) {
            List<ReactionSpec> extra = specific.get(type);
            if (extra == null) {
                byClick[type.ordinal()] = all;
            } else {
                List<ReactionSpec> merged = new ArrayList<>(common.size() + extra.size());
                merged.addAll(common);
                merged.addAll(extra);
                byClick[type.ordinal()] = ReactionPlan.compile(merged, compiler);
            }
        }
    }

    ReactionPlan actions(@Nullable ClickType click) {
        return click == null ? all : byClick[click.ordinal()];
    }

    static ReactionPlan compile(List<ReactionSpec> specs, MenuRegistry registry) {
        return ReactionPlan.compile(specs, guiCompiler(registry));
    }

    static ActionResult execute(
            ReactionPlan plan,
            @Nullable ItemClick click,
            @Nullable Player player,
            MenuSession session,
            MenuRegistry registry
    ) {
        if (plan == null || plan.isEmpty()) {
            return ActionResult.OK;
        }
        GuiEvalContext ctx = new GuiEvalContext(click, player, session, registry);
        com.aether.action.ActionResult raw;
        try {
            raw = registry.withPlaceholders(() -> plan.execute(ctx));
        } finally {
            session.invalidateRenderFrame();
        }
        return toGuiResult(raw);
    }

    private static ActionResult toGuiResult(com.aether.action.ActionResult raw) {
        if (raw instanceof com.aether.action.ActionResult.Stop) {
            return ActionResult.RETURN;
        }
        if (raw instanceof com.aether.action.ActionResult.Fail fail) {
            return "SKIPPED".equals(fail.code()) ? ActionResult.SKIPPED : ActionResult.FAIL;
        }
        return ActionResult.OK;
    }

    private static ReactionPlan.Compiler guiCompiler(MenuRegistry registry) {
        return new ReactionPlan.Compiler() {
            @Override
            public Action compileAction(String raw) {
                MenuAction action = MenuAction.compile(raw, registry);
                if (action == MenuAction.NOOP) {
                    return Action.NOOP;
                }
                if (action instanceof MenuAction.DelayAction delay) {
                    return ctx -> com.aether.action.ActionResult.delay(delay.ticks());
                }
                if (action == MenuAction.BACK) {
                    return ctx -> {
                        if (!(ctx instanceof GuiEvalContext gui)) {
                            return com.aether.action.ActionResult.CONTINUE;
                        }
                        if (gui.click != null && gui.session.get(MenuAction.BACK_HANDLER) == null) {
                            ItemClick currentClick = gui.click;
                            gui.click = null;
                            return new com.aether.action.ActionResult.Pending(
                                    currentClick.window().backOrClose().thenApply(unused -> com.aether.action.ActionResult.CONTINUE)
                            );
                        }
                        return fromGuiResult(MenuAction.BACK.executeWithResult(gui.click, gui.player, gui.session, gui.registry));
                    };
                }
                return ctx -> {
                    if (!(ctx instanceof GuiEvalContext gui)) {
                        return com.aether.action.ActionResult.CONTINUE;
                    }
                    return fromGuiResult(action.executeWithResult(gui.click, gui.player, gui.session, gui.registry));
                };
            }

            @Override
            public ConditionExpr compileCondition(@Nullable Object expression) {
                MenuCondition condition = MenuCondition.compile(expression, registry.conditionEvaluators());
                if (condition == MenuCondition.ALWAYS_TRUE) {
                    return ConditionExpr.ALWAYS_TRUE;
                }
                if (condition == MenuCondition.ALWAYS_FALSE) {
                    return ConditionExpr.ALWAYS_FALSE;
                }
                return ctx -> {
                    if (ctx instanceof GuiEvalContext gui) {
                        ItemClick click = gui.click;
                        int slot = click != null ? click.windowSlot() : -1;
                        return condition.test(
                                gui.player,
                                gui.session,
                                slot,
                                condition.usesSlotState() ? SlotStateController.from(click) : null,
                                click != null ? click.clickType() : null
                        );
                    }
                    return condition.test(ctx.player(), MenuSession.EMPTY);
                };
            }

            @Override
            public com.aether.action.ActionResult dispatch(
                    String selector,
                    EvalContext source,
                    java.util.function.Consumer<EvalContext> continuation
            ) {
                GuiEvalContext gui = source instanceof GuiEvalContext g ? g : null;
                return TargetResolver.execute(selector, EvalContext.of(registry.plugin(), source.player()), recipient -> {
                    Player viewer = recipient.player();
                    if (viewer == null) return;
                    boolean same = gui != null && viewer == gui.player;
                    MenuSession audienceSession = same ? gui.session : MenuSession.EMPTY;
                    GuiEvalContext targetCtx = new GuiEvalContext(same ? gui.click : null, viewer, audienceSession, registry);
                    try {
                        registry.withPlaceholders(() -> {
                            continuation.accept(targetCtx);
                            return null;
                        });
                    } finally {
                        audienceSession.invalidateRenderFrame();
                    }
                });
            }
        };
    }

    private static com.aether.action.ActionResult fromGuiResult(ActionResult result) {
        return switch (result) {
            case OK -> com.aether.action.ActionResult.CONTINUE;
            case RETURN -> com.aether.action.ActionResult.STOP;
            case FAIL -> com.aether.action.ActionResult.fail("GUI_ACTION_FAILED", null);
            case SKIPPED -> com.aether.action.ActionResult.fail("SKIPPED", null);
        };
    }

    private static final class GuiEvalContext implements EvalContext {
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
            return session.findNormalizedConditionValue(key.trim().toLowerCase(java.util.Locale.ROOT), player);
        }

        @Override
        public boolean hasContextTag(String tag) {
            String active = session.contextTag();
            return active != null && active.equalsIgnoreCase(tag);
        }

        @Override
        public void scheduleReactionContinuation(long ticks, Runnable resume) {
            Plugin plugin = registry.plugin();
            if (player != null && plugin != null && plugin.isEnabled()) {
                ItemClick capturedClick = this.click;
                player.getScheduler().runDelayed(plugin, task -> {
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
        public void onDeferredReactionComplete(com.aether.action.ActionResult result) {
            session.invalidateRenderFrame();
        }
    }
}
