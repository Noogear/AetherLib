package com.aether.gui.menu;

import com.aether.action.ReactionSpec;
import com.aether.action.EvalContext;
import com.aether.action.TargetResolver;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class CompiledReactionPlan {
    private record Resume(CompiledReaction[] code, int start, @Nullable Resume next) {}

    private static final ClickType[] CLICKS = ClickType.values();
    private final CompiledReaction[] all;
    private final CompiledReaction[][] byClick = new CompiledReaction[CLICKS.length][];

    CompiledReactionPlan(Map<String, List<ReactionSpec>> actions, MenuRegistry registry) {
        List<ReactionSpec> common = new ArrayList<>();
        Map<ClickType, List<ReactionSpec>> specific = new java.util.EnumMap<>(ClickType.class);
        actions.forEach((key, reactions) -> {
            if ("all".equalsIgnoreCase(key)) common.addAll(reactions);
            else for (ClickType type : MenuAction.mapClickTypes(key)) {
                specific.computeIfAbsent(type, unused -> new ArrayList<>()).addAll(reactions);
            }
        });
        all = compile(common, registry);
        for (ClickType type : CLICKS) {
            List<ReactionSpec> extra = specific.get(type);
            if (extra == null) {
                byClick[type.ordinal()] = all;
            } else {
                List<CompiledReaction> code = new ArrayList<>(List.of(all));
                append(extra, registry, code);
                byClick[type.ordinal()] = code.toArray(CompiledReaction[]::new);
            }
        }
    }

    CompiledReaction[] actions(@Nullable ClickType click) {
        return click == null ? all : byClick[click.ordinal()];
    }

    static CompiledReaction[] compile(List<ReactionSpec> specs, MenuRegistry registry) {
        List<CompiledReaction> code = new ArrayList<>(specs.size());
        append(specs, registry, code);
        return code.toArray(CompiledReaction[]::new);
    }

    private static void append(List<ReactionSpec> specs, MenuRegistry registry, List<CompiledReaction> code) {
        for (ReactionSpec spec : specs) {
            switch (spec) {
                case ReactionSpec.ActionLine line -> {
                    MenuAction action = MenuAction.compile(line.raw(), registry);
                    if (action != MenuAction.NOOP) code.add(new CompiledReaction.Execute(action));
                }
                case ReactionSpec.WeightedRandom random -> code.add(new CompiledReaction.Draw(random,
                        random.entries().stream().map(entry -> compile(entry.actions(), registry)).toList()));
                case ReactionSpec.Targeted target -> code.add(new CompiledReaction.Targeted(target.selector(),
                        MenuCondition.compile(target.filter(), registry.conditionEvaluators()), compile(target.actions(), registry)));
                case ReactionSpec.Conditional branch -> {
                    int test = code.size();
                    code.add(null);
                    append(branch.actions(), registry, code);
                    int jump = code.size();
                    code.add(null);
                    code.set(test, new CompiledReaction.Branch(
                            MenuCondition.compile(branch.condition(), registry.conditionEvaluators()), code.size()));
                    append(branch.deny(), registry, code);
                    code.set(jump, new CompiledReaction.Jump(code.size()));
                }
            }
        }
    }

    static ActionResult execute(CompiledReaction[] code, @Nullable ItemClick click, @Nullable Player player,
                                MenuSession session, MenuRegistry registry) {
        return executeFrom(code, 0, click, player, session, registry, null);
    }

    private static ActionResult executeFrom(CompiledReaction[] code, int pc, @Nullable ItemClick click,
                                            @Nullable Player player, MenuSession session, MenuRegistry registry, @Nullable Resume next) {
        int start = pc;
        try {
            return registry.withPlaceholders(() -> run(code, start, click, player, session, registry, next));
        } finally {
            session.invalidateRenderFrame();
        }
    }

    private static ActionResult run(CompiledReaction[] code, int pc, @Nullable ItemClick click,
                                    @Nullable Player player, MenuSession session, MenuRegistry registry, @Nullable Resume next) {
        while (true) {
            if (pc == code.length) {
                if (next == null) return ActionResult.OK;
                code = next.code();
                pc = next.start();
                next = next.next();
                continue;
            }
            switch (code[pc++]) {
                case CompiledReaction.Branch branch -> {
                    int slot = click != null ? click.windowSlot() : -1;
                    if (!branch.condition().test(player, session, slot,
                            branch.condition().usesSlotState() ? SlotStateController.from(click) : null,
                            click != null ? click.clickType() : null)) {
                        pc = branch.otherwise();
                    }
                }
                case CompiledReaction.Jump jump -> pc = jump.target();
                case CompiledReaction.Draw draw -> {
                    int[] picks = draw.random().select();
                    if (pc < code.length) next = new Resume(code, pc, next);
                    for (int index = picks.length - 1; index > 0; index--) {
                        next = new Resume(draw.entries().get(picks[index]), 0, next);
                    }
                    code = draw.entries().get(picks[0]);
                    pc = 0;
                }
                case CompiledReaction.Targeted target -> {
                    var dispatchResult = TargetResolver.execute(target.selector(), EvalContext.of(registry.plugin(), player), recipient -> {
                        Player viewer = recipient.player();
                        if (viewer == null) return;
                        boolean same = viewer == player;
                        var audienceSession = same ? session : MenuSession.EMPTY;
                        if (target.filter().test(viewer, audienceSession)) {
                            execute(target.actions(), same ? click : null, viewer, audienceSession, registry);
                        }
                    });
                    if (dispatchResult instanceof com.aether.action.ActionResult.Stop) {
                        return ActionResult.RETURN;
                    }
                    if (dispatchResult instanceof com.aether.action.ActionResult.Fail) {
                        return ActionResult.FAIL;
                    }
                }
                case CompiledReaction.Execute step -> {
                    if (step.action() instanceof MenuAction.DelayAction delay) {
                        Plugin plugin = registry.plugin();
                        if ((pc < code.length || next != null) && player != null && plugin != null && plugin.isEnabled()) {
                            var resume = new Resume(code, pc, next);
                            player.getScheduler().runDelayed(plugin, task -> {
                                if (click == null || click.window().isOpen()) {
                                    executeFrom(resume.code(), resume.start(), click, player, session, registry, resume.next());
                                }
                            }, null, delay.ticks());
                            return ActionResult.OK;
                        }
                    } else if (step.action() == MenuAction.BACK && click != null && (pc < code.length || next != null)
                            && session.get(MenuAction.BACK_HANDLER) == null) {
                        var resume = new Resume(code, pc, next);
                        click.window().backOrClose().thenRun(() -> executeFrom(resume.code(), resume.start(), null, player, session, registry, resume.next()));
                        return ActionResult.OK;
                    } else {
                        ActionResult result = step.action().executeWithResult(click, player, session, registry);
                        if (result != ActionResult.OK) return result;
                    }
                }
            }
        }
    }
}
