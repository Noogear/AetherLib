package com.aether.text.placeholder;

import com.aether.common.math.FastNumberParser;
import com.aether.text.AetherText;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

/**
 * Pre-compiled PlaceholderAPI slot entry referenced by integer index inside an invocation frame.
 * Supports actor, target, and relational subjects with inline numeric default fallback.
 */
public record CompiledPapiSlot(
        String normalizedToken,
        CompiledPlaceholderTemplate template,
        double defaultValue,
        byte subjectKind
) {
    public static final byte SUBJECT_ACTOR = 0;
    public static final byte SUBJECT_TARGET = 1;
    public static final byte SUBJECT_RELATIONAL = 2;
    public static final CompiledPapiSlot[] EMPTY_ARRAY = new CompiledPapiSlot[0];

    public @Nullable String evaluateString(@Nullable Player actor, @Nullable LivingEntity target) {
        ExternalPlaceholderBackend backend = AetherText.externalPlaceholderBackend();
        if (backend == null || !backend.isAvailable()) return null;
        OfflinePlayer owner;
        Player viewer;
        switch (subjectKind) {
            case SUBJECT_TARGET -> {
                if (!(target instanceof OfflinePlayer op)) return null;
                owner = op;
                viewer = actor;
            }
            case SUBJECT_RELATIONAL -> {
                if (actor == null || !(target instanceof Player tp)) return null;
                owner = tp;
                viewer = actor;
            }
            default -> {
                owner = actor;
                viewer = actor;
            }
        }
        String out = template.evaluatePlain(backend, owner, viewer);
        return normalizedToken.equals(out) ? null : out;
    }

    public double evaluateDouble(@Nullable Player actor, @Nullable LivingEntity target) {
        String raw = evaluateString(actor, target);
        return FastNumberParser.parseDouble(raw, defaultValue);
    }
}
