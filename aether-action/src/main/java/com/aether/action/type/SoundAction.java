package com.aether.action.type;

import com.aether.action.Action;
import com.aether.action.ActionKeys;
import com.aether.action.ActionResult;
import com.aether.action.ActionType;
import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.text.SoundSpec;
import org.bukkit.Particle;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;

/** Builtin sound and particle visual feedback actions. */
public final class SoundAction {

    private SoundAction() {}

    public static List<ActionType> types() {
        return List.of(
                ActionType.feedback(ActionKeys.aether("sound"), SoundAction::compileSound,
                        ParamSpec.of("sound", ParamType.SOUND, true),
                        ParamSpec.decimal("volume", false, 1.0, 0.0, 10.0),
                        ParamSpec.decimal("pitch", false, 1.0, 0.5, 2.0)),
                ActionType.feedback(ActionKeys.aether("particle"), SoundAction::compileParticle,
                        ParamSpec.of("particle", ParamType.PARTICLE, true),
                        ParamSpec.integer("count", false, 8, 1.0, 200.0))
        );
    }

    private static Action compileSound(String payload) {
        SoundSpec spec = SoundSpec.parse(payload);
        return ctx -> {
            if (ctx.playSound(payload)) return ActionResult.CONTINUE;
            if (ctx.player() != null && !spec.isSilent()) {
                spec.play(ctx.player());
            }
            return ActionResult.CONTINUE;
        };
    }

    private static Action compileParticle(String payload) {
        if (!ActionType.hasDynamicToken(payload)) {
            String[] parts = payload.split("[: ,]+");
            Particle resolved = null;
            int count = 8;
            if (parts.length > 0) {
                try {
                    resolved = Particle.valueOf(parts[0].trim().toUpperCase(Locale.ROOT));
                    count = parts.length >= 2 ? (int) Math.max(1, TitleAction.parseLong(parts[1], 8)) : 8;
                } catch (IllegalArgumentException ignored) {}
            }
            if (resolved == null) return Action.NOOP;
            Particle finalParticle = resolved;
            int finalCount = count;
            return ctx -> {
                Player p = ctx.player();
                if (p != null) {
                    p.getWorld().spawnParticle(finalParticle, p.getLocation().add(0, 1.0, 0), finalCount, 0.35, 0.35, 0.35, 0.02);
                }
                return ActionResult.CONTINUE;
            };
        }
        return ctx -> {
            Player p = ctx.player();
            if (p == null) return ActionResult.CONTINUE;
            String[] parts = ctx.expand(payload).split("[: ,]+");
            if (parts.length > 0) {
                try {
                    Particle particle = Particle.valueOf(parts[0].trim().toUpperCase(Locale.ROOT));
                    int count = parts.length >= 2 ? (int) Math.max(1, TitleAction.parseLong(parts[1], 8)) : 8;
                    p.getWorld().spawnParticle(particle, p.getLocation().add(0, 1.0, 0), count, 0.35, 0.35, 0.35, 0.02);
                } catch (IllegalArgumentException ignored) {}
            }
            return ActionResult.CONTINUE;
        };
    }
}
