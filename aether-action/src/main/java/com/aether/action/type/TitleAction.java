package com.aether.action.type;

import com.aether.action.Action;
import com.aether.action.ActionKeys;
import com.aether.action.ActionResult;
import com.aether.action.ActionType;
import com.aether.action.meta.ParamSpec;
import com.aether.text.AetherText;
import com.aether.text.CompiledMessage;
import com.aether.text.RichMessageSpec;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.title.Title;
import org.bukkit.entity.Player;

import java.time.Duration;
import java.util.List;

/** Builtin title and bossbar HUD feedback actions. */
public final class TitleAction {

    private TitleAction() {}

    public static List<ActionType> types() {
        return List.of(
                ActionType.feedback(ActionKeys.aether("title"), TitleAction::compileTitle,
                        ParamSpec.miniMessage("main", true),
                        ParamSpec.miniMessage("sub", false),
                        ParamSpec.integer("fadeIn", false, 500, 0.0, 60000.0),
                        ParamSpec.integer("stay", false, 3000, 0.0, 60000.0),
                        ParamSpec.integer("fadeOut", false, 500, 0.0, 60000.0)
                ).withSeparator("|"),
                ActionType.feedback(ActionKeys.aether("bossbar"), TitleAction::compileBossbar,
                        ParamSpec.miniMessage("text", true),
                        ParamSpec.select("color", false,
                                List.of("PINK", "BLUE", "RED", "GREEN", "YELLOW", "PURPLE", "WHITE"), "PURPLE"),
                        ParamSpec.select("overlay", false,
                                List.of("PROGRESS", "NOTCHED_6", "NOTCHED_10", "NOTCHED_12", "NOTCHED_20"), "PROGRESS"),
                        ParamSpec.integer("duration", false, 4000, 100.0, 120000.0)
                ).withSeparator("|")
        );
    }

    private static Action compileTitle(String payload) {
        String[] parts = payload.split("\\|", -1);
        String mainRaw = parts[0];
        String subRaw = parts.length >= 2 ? parts[1] : "";
        CompiledMessage mainTpl = CompiledMessage.compile(mainRaw);
        CompiledMessage subTpl = subRaw.isEmpty() ? CompiledMessage.EMPTY : CompiledMessage.compile(subRaw);
        long fadeIn = parts.length >= 3 ? parseLong(parts[2], RichMessageSpec.DEFAULT_FADE_IN_MS) : RichMessageSpec.DEFAULT_FADE_IN_MS;
        long stay = parts.length >= 4 ? parseLong(parts[3], RichMessageSpec.DEFAULT_STAY_MS) : RichMessageSpec.DEFAULT_STAY_MS;
        long fadeOut = parts.length >= 5 ? parseLong(parts[4], RichMessageSpec.DEFAULT_FADE_OUT_MS) : RichMessageSpec.DEFAULT_FADE_OUT_MS;
        Title.Times times = Title.Times.times(Duration.ofMillis(fadeIn), Duration.ofMillis(stay), Duration.ofMillis(fadeOut));
        return ctx -> {
            Player p = ctx.player();
            if (p == null) return ActionResult.CONTINUE;
            TagResolver res = ctx.tagResolver();
            Component customMain = mainRaw.isEmpty() ? Component.empty() : ctx.renderComponent(mainRaw);
            Component customSub = subRaw.isEmpty() ? Component.empty() : ctx.renderComponent(subRaw);
            Component main = customMain != null ? customMain : mainTpl.renderWithPrefix(ctx.locale(), null, null, p, p, res);
            Component sub = customSub != null ? customSub : subTpl.renderWithPrefix(ctx.locale(), null, null, p, p, res);
            p.showTitle(Title.title(main, sub, times));
            return ActionResult.CONTINUE;
        };
    }

    private static Action compileBossbar(String payload) {
        String[] parts = payload.split("\\|", -1);
        String text = parts[0];
        BossBar.Color color = parts.length >= 2
                ? RichMessageSpec.parseBossBarColor(parts[1], BossBar.Color.PURPLE) : BossBar.Color.PURPLE;
        BossBar.Overlay overlay = parts.length >= 3
                ? RichMessageSpec.parseBossBarOverlay(parts[2], BossBar.Overlay.PROGRESS) : BossBar.Overlay.PROGRESS;
        long durationMs = parts.length >= 4
                ? parseLong(parts[3], RichMessageSpec.DEFAULT_BOSSBAR_DURATION_MS) : RichMessageSpec.DEFAULT_BOSSBAR_DURATION_MS;
        RichMessageSpec precompiled = new RichMessageSpec(
                null, null, null, null, 0L, 0L, 0L, null, text, color, overlay, 1.0f, durationMs);
        return ctx -> {
            Player p = ctx.player();
            if (p != null) {
                precompiled.deliver(p, ctx.locale(), null, ctx.tagResolver(), ctx.plugin(),
                        AetherText.externalPlaceholderBackend(), p, p);
            }
            return ActionResult.CONTINUE;
        };
    }

    static long parseLong(String s, long fallback) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
