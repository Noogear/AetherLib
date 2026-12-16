package com.aether.action;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.List;

@FunctionalInterface
public interface Action {

    Action NOOP = ctx -> ActionResult.CONTINUE;
    Action STOP = ctx -> ActionResult.STOP;

    ActionResult execute(EvalContext ctx);

    static void executeAll(@Nullable List<Action> actions, EvalContext ctx) {
        executeAllResult(actions, ctx);
    }

    static ActionResult executeAllResult(@Nullable List<Action> actions, EvalContext ctx) {
        if (actions == null || actions.isEmpty()) {
            return ActionResult.CONTINUE;
        }
        return executeSequence(actions, 0, ctx);
    }

    static ActionResult executeSequence(List<Action> actions, int startIndex, EvalContext ctx) {
        for (int i = startIndex; i < actions.size(); i++) {
            if (ReactionCancellation.isCancelled(ctx)) return ActionResult.STOP;
            Action action = actions.get(i);
            if (action == null) continue;
            ActionResult res = action.execute(ctx);
            if (res instanceof ActionResult.Stop || res instanceof ActionResult.Fail) {
                return res;
            }
            if (res instanceof ActionResult.Delay delay) {
                int nextIdx = i + 1;
                if (nextIdx >= actions.size()) {
                    return res;
                }
                scheduleResume(ctx, delay.ticks(), () -> executeSequence(actions, nextIdx, ctx));
                return res;
            }
        }
        return ActionResult.CONTINUE;
    }

    static void scheduleResume(EvalContext ctx, long ticks, Runnable resume) {
        Plugin plugin = ctx.plugin();
        ReactionCancellation token = ctx.attachment(ReactionCancellation.KEY);
        if (plugin == null || !plugin.isEnabled() || Bukkit.getServer() == null
                || (token != null && token.isCancelled())) {
            return;
        }
        long delay = Math.max(1L, ticks);
        Player player = ctx.player();
        io.papermc.paper.threadedregions.scheduler.ScheduledTask task;
        if (player != null) {
            task = player.getScheduler().runDelayed(plugin, scheduled -> {
                if (token != null) token.untrack(scheduled);
                if (player.isOnline() && (token == null || !token.isCancelled())) resume.run();
            }, null, delay);
        } else {
            task = Bukkit.getGlobalRegionScheduler().runDelayed(plugin, scheduled -> {
                if (token != null) token.untrack(scheduled);
                if (token == null || !token.isCancelled()) resume.run();
            }, delay);
        }
        if (token != null) {
            token.track(task);
        }
    }
}
