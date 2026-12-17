package com.aether.action.type;

import com.aether.action.ActionKeys;
import com.aether.action.ActionResult;
import com.aether.action.ActionType;
import com.aether.action.UiActionHost;
import com.aether.action.meta.ActionRole;
import com.aether.action.meta.ParamSpec;
import org.bukkit.entity.Player;

import java.util.List;

/** Builtin UI navigation actions ({@code close}, {@code open}, {@code back}, {@code page}, {@code refresh}, {@code call}). */
public final class UiRouteAction {

    private UiRouteAction() {}

    public static List<ActionType> types() {
        return List.of(
                ActionType.noArg(ActionKeys.aether("close"), ActionRole.UI, ctx -> {
                    UiActionHost host = ctx.attachment(UiActionHost.KEY);
                    if (host != null) return host.close();
                    Player p = ctx.player();
                    if (p != null) p.closeInventory();
                    return ActionResult.CONTINUE;
                }),
                ActionType.ui(ActionKeys.aether("open"), payload -> ctx -> {
                    UiActionHost host = ctx.attachment(UiActionHost.KEY);
                    return host != null ? host.open(payload) : ActionResult.CONTINUE;
                }, ParamSpec.string("target", true)),
                ActionType.noArg(ActionKeys.aether("back"), ActionRole.UI, ctx -> {
                    UiActionHost host = ctx.attachment(UiActionHost.KEY);
                    return host != null ? host.back() : ActionResult.CONTINUE;
                }),
                ActionType.ui(ActionKeys.aether("page"), payload -> ctx -> {
                    UiActionHost host = ctx.attachment(UiActionHost.KEY);
                    return host != null ? host.page(payload) : ActionResult.CONTINUE;
                }, ParamSpec.string("page", true)),
                ActionType.noArg(ActionKeys.aether("refresh"), ActionRole.UI, ctx -> {
                    UiActionHost host = ctx.attachment(UiActionHost.KEY);
                    return host != null ? host.refresh() : ActionResult.CONTINUE;
                }),
                ActionType.ui(ActionKeys.aether("call"), payload -> ctx -> {
                    UiActionHost host = ctx.attachment(UiActionHost.KEY);
                    return host != null ? host.call(payload) : ActionResult.CONTINUE;
                }, ParamSpec.string("handler", true))
        );
    }
}
