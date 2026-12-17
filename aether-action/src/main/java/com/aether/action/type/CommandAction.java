package com.aether.action.type;

import com.aether.action.Action;
import com.aether.action.ActionKeys;
import com.aether.action.ActionResult;
import com.aether.action.ActionType;
import com.aether.action.EvalContext;
import com.aether.action.meta.ActionRole;
import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.List;

/** Builtin console/player command execution and flow-control actions ({@code delay}, {@code return}). */
public final class CommandAction {

    private CommandAction() {}

    public static List<ActionType> types() {
        return List.of(
                ActionType.reward(ActionKeys.aether("console"), payload -> compileCommand(payload, true),
                        ParamSpec.of("command", ParamType.COMMAND, true)),
                ActionType.flow(ActionKeys.aether("command"), payload -> compileCommand(payload, false),
                        ParamSpec.of("command", ParamType.COMMAND, true)),
                ActionType.flow(ActionKeys.aether("delay"), CommandAction::compileDelay,
                        ParamSpec.integer("ticks", true, 20, 1.0, 72000.0)),
                ActionType.noArg(ActionKeys.aether("return"), ActionRole.FLOW, Action.STOP)
        );
    }

    private static Action compileDelay(String payload) {
        long ticks = Math.max(1L, TitleAction.parseLong(payload, 20L));
        ActionResult delayResult = ActionResult.delay(ticks);
        return _ -> delayResult;
    }

    private static Action compileCommand(String payload, boolean console) {
        if (!ActionType.hasDynamicToken(payload)) {
            String cmd = stripLeadingSlash(payload);
            if (cmd.isEmpty()) return Action.NOOP;
            return ctx -> {
                ActionResult intercepted = ctx.dispatchCommand(payload, console);
                if (intercepted != null) return intercepted;
                return executeDefaultCommand(ctx, cmd, console);
            };
        }
        return ctx -> {
            ActionResult intercepted = ctx.dispatchCommand(payload, console);
            if (intercepted != null) return intercepted;
            String cmd = stripLeadingSlash(ctx.expand(payload));
            return cmd.isEmpty() ? ActionResult.CONTINUE : executeDefaultCommand(ctx, cmd, console);
        };
    }

    private static ActionResult executeDefaultCommand(EvalContext ctx, String cmd, boolean console) {
        if (Bukkit.getServer() == null) return ActionResult.CONTINUE;
        if (!console) {
            Player p = ctx.player();
            if (p != null) p.performCommand(cmd);
            return ActionResult.CONTINUE;
        }
        Plugin plugin = ctx.plugin();
        if (plugin == null || !plugin.isEnabled()) {
            plugin = Bukkit.getPluginManager().getPlugin("AetherLib");
        }
        if (plugin != null && plugin.isEnabled()) {
            Bukkit.getGlobalRegionScheduler().execute(plugin, () ->
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd));
        } else if (Bukkit.isGlobalTickThread()) {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
        }
        return ActionResult.CONTINUE;
    }

    private static String stripLeadingSlash(String s) {
        String trimmed = s.trim();
        return trimmed.startsWith("/") ? trimmed.substring(1).trim() : trimmed;
    }
}
