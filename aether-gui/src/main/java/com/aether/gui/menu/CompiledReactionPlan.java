package com.aether.gui.menu;

import com.aether.action.ReactionSpec;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class CompiledReactionPlan {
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
        return executeFrom(code, 0, click, player, session, registry);
    }

    private static ActionResult executeFrom(CompiledReaction[] code, int pc, @Nullable ItemClick click,
                                            @Nullable Player player, MenuSession session, MenuRegistry registry) {
        int start = pc;
        try {
            return registry.withPlaceholders(() -> run(code, start, click, player, session, registry));
        } finally {
            session.invalidateRenderFrame();
        }
    }

    private static ActionResult run(CompiledReaction[] code, int pc, @Nullable ItemClick click,
                                    @Nullable Player player, MenuSession session, MenuRegistry registry) {
        while (pc < code.length) {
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
                case CompiledReaction.Execute step -> {
                    if (step.action() instanceof MenuAction.DelayAction delay) {
                        Plugin plugin = registry.plugin();
                        if (pc < code.length && player != null && plugin != null && plugin.isEnabled()) {
                            int resume = pc;
                            player.getScheduler().runDelayed(plugin, task -> {
                                if (click == null || click.window().isOpen()) {
                                    executeFrom(code, resume, click, player, session, registry);
                                }
                            }, null, delay.ticks());
                            return ActionResult.OK;
                        }
                    } else if (step.action() == MenuAction.BACK && click != null && pc < code.length
                            && session.get(MenuAction.BACK_HANDLER) == null) {
                        int resume = pc;
                        click.window().backOrClose().thenRun(() -> executeFrom(code, resume, null, player, session, registry));
                        return ActionResult.OK;
                    } else {
                        ActionResult result = step.action().executeWithResult(click, player, session, registry);
                        if (result != ActionResult.OK) return result;
                    }
                }
            }
        }
        return ActionResult.OK;
    }
}
