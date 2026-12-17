package com.aether.action.type;

import com.aether.action.Action;
import com.aether.action.ActionKeys;
import com.aether.action.ActionResult;
import com.aether.action.ActionType;
import com.aether.action.meta.ParamSpec;
import com.aether.text.CompiledMessage;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.List;

/** Builtin chat/broadcast/actionbar feedback actions. */
public final class MessageAction {

    private MessageAction() {}

    public static List<ActionType> types() {
        return List.of(
                ActionType.feedback(ActionKeys.aether("tell"), MessageAction::compileTell,
                        ParamSpec.miniMessage("message", true)),
                ActionType.feedback(ActionKeys.aether("broadcast"), MessageAction::compileBroadcast,
                        ParamSpec.miniMessage("message", true)),
                ActionType.feedback(ActionKeys.aether("actionbar"), MessageAction::compileActionbar,
                        ParamSpec.miniMessage("message", true))
        );
    }

    private static Action compileTell(String payload) {
        boolean potentialKey = !payload.contains("<") && !payload.contains(" ") && !payload.contains("{");
        CompiledMessage compiled = CompiledMessage.compile(payload);
        return ctx -> {
            Player p = ctx.player();
            if (p == null) return ActionResult.CONTINUE;
            Component custom = ctx.renderComponent(payload);
            if (custom != null) {
                if (!custom.equals(Component.empty())) p.sendMessage(custom);
                return ActionResult.CONTINUE;
            }
            TagResolver res = ctx.tagResolver();
            if (potentialKey) {
                Component localized = ctx.resolveLangKey(payload, res);
                if (localized != null && !localized.equals(Component.empty())) {
                    p.sendMessage(localized);
                    return ActionResult.CONTINUE;
                }
            }
            Component rendered = compiled.renderWithPrefix(ctx.locale(), null, null, p, p, res);
            if (!rendered.equals(Component.empty())) p.sendMessage(rendered);
            return ActionResult.CONTINUE;
        };
    }

    private static Action compileBroadcast(String payload) {
        CompiledMessage compiled = CompiledMessage.compile(payload);
        return ctx -> {
            if (Bukkit.getServer() == null) return ActionResult.CONTINUE;
            Player p = ctx.player();
            Component custom = ctx.renderComponent(payload);
            Component msg = custom != null
                    ? custom
                    : compiled.renderWithPrefix(ctx.locale(), null, null, p, p, ctx.tagResolver());
            if (!msg.equals(Component.empty())) {
                for (Player online : Bukkit.getOnlinePlayers()) {
                    online.sendMessage(msg);
                }
            }
            return ActionResult.CONTINUE;
        };
    }

    private static Action compileActionbar(String payload) {
        CompiledMessage compiled = CompiledMessage.compile(payload);
        return ctx -> {
            Player p = ctx.player();
            if (p == null) return ActionResult.CONTINUE;
            Component custom = ctx.renderComponent(payload);
            Component rendered = custom != null
                    ? custom
                    : compiled.renderWithPrefix(ctx.locale(), null, null, p, p, ctx.tagResolver());
            p.sendActionBar(rendered);
            return ActionResult.CONTINUE;
        };
    }
}
