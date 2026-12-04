package com.aether.command.help;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Immutable self-describing metadata automatically derived from the command IR (single source of
 * truth — never duplicated manually alongside Brigadier builders).
 */
public record CommandMeta(
        String slotId,
        String literal,
        List<String> aliases,
        String usage,
        String descriptionKey,
        @Nullable String permission,
        String category,
        String ownerId
) {
    public CommandMeta {
        Objects.requireNonNull(slotId, "slotId");
        Objects.requireNonNull(literal, "literal");
        aliases = aliases != null ? List.copyOf(aliases) : List.of();
        usage = (usage == null || usage.isBlank()) ? literal : usage.trim();
        descriptionKey = descriptionKey != null ? descriptionKey.trim() : "";
        if (permission != null && permission.isBlank()) {
            permission = null;
        }
        category = (category == null || category.isBlank()) ? "general" : category.trim().toLowerCase(Locale.ROOT);
        ownerId = (ownerId == null || ownerId.isBlank()) ? "core" : ownerId.trim();
    }

    public String displayLiteral() {
        if (aliases.isEmpty()) {
            return literal;
        }
        return literal + "|" + String.join("|", aliases);
    }
}
