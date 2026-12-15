package com.aether.action.delivery;

import com.aether.action.EvalContext;
import com.aether.action.ReactionPlan;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

public record DeliveryRequest(
        UUID playerId,
        String ownerScope,
        Object ownerKey,
        String scopeId,
        @Nullable String sourceType,
        @Nullable String sourceId,
        @Nullable String title,
        @Nullable Component titleComponent,
        ReactionPlan reactionPlan,
        List<ItemStack> itemPreview,
        List<RewardDisplay> displays,
        EvalContext context
) {
    public DeliveryRequest {
        Objects.requireNonNull(playerId, "playerId");
        ownerScope = normalizeOwnerScope(ownerScope);
        ownerKey = normalizeOwnerKey(ownerScope, ownerKey);
        scopeId = formatScopeId(ownerKey);
        Objects.requireNonNull(reactionPlan, "reactionPlan");
        Objects.requireNonNull(context, "context");
        itemPreview = itemPreview == null ? List.of() : itemPreview.stream().map(ItemStack::clone).toList();
        displays = displays == null ? List.of() : List.copyOf(displays);
        if (title == null && titleComponent != null) {
            title = PlainTextComponentSerializer.plainText().serialize(titleComponent);
        }
    }

    public DeliveryRequest(UUID playerId, String ownerScope, Object ownerKey,
                           @Nullable String sourceType, @Nullable String sourceId, @Nullable String title,
                           ReactionPlan reactionPlan, List<ItemStack> itemPreview,
                           List<RewardDisplay> displays, EvalContext context) {
        this(playerId, ownerScope, ownerKey, canonicalScopeId(ownerScope, ownerKey),
                sourceType, sourceId, title, null, reactionPlan, itemPreview, displays, context);
    }

    public DeliveryRequest(UUID playerId, String ownerScope, Object ownerKey,
                           @Nullable String sourceType, @Nullable String sourceId, @Nullable Component titleComponent,
                           ReactionPlan reactionPlan, List<ItemStack> itemPreview,
                           List<RewardDisplay> displays, EvalContext context) {
        this(playerId, ownerScope, ownerKey, canonicalScopeId(ownerScope, ownerKey),
                sourceType, sourceId, null, titleComponent, reactionPlan, itemPreview, displays, context);
    }

    private static String canonicalScopeId(String ownerScope, Object ownerKey) {
        return formatScopeId(normalizeOwnerKey(normalizeOwnerScope(ownerScope), ownerKey));
    }

    public static String normalizeOwnerScope(@Nullable String ownerScope) {
        if (ownerScope == null || ownerScope.isBlank()) {
            throw new IllegalArgumentException("ownerScope must not be blank");
        }
        String normalized = ownerScope.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "PLAYER", "SERVER", "ISLAND", "TEAM" -> normalized;
            default -> throw new IllegalArgumentException("Invalid ownerScope: " + ownerScope);
        };
    }

    public static Object normalizeOwnerKey(String ownerScope, @Nullable Object ownerKey) {
        Objects.requireNonNull(ownerKey, "ownerKey");
        return switch (normalizeOwnerScope(ownerScope)) {
            case "PLAYER" -> {
                if (ownerKey instanceof UUID uuid) yield uuid;
                if (ownerKey instanceof String text) yield UUID.fromString(text);
                throw new IllegalArgumentException("Player scope key must be a UUID");
            }
            case "SERVER" -> {
                String value = ownerKey.toString();
                if ("global".equalsIgnoreCase(value) || "SERVER".equalsIgnoreCase(value)) yield "global";
                throw new IllegalArgumentException("Server scope key must be global");
            }
            default -> {
                if (ownerKey instanceof UUID uuid) yield uuid;
                if (ownerKey instanceof String text) {
                    String trimmed = text.trim();
                    if (trimmed.isEmpty() || trimmed.length() > 64) {
                        throw new IllegalArgumentException("Invalid scope key");
                    }
                    UUID parsed = tryParseCanonicalUuid(trimmed);
                    yield parsed != null ? parsed : trimmed;
                }
                throw new IllegalArgumentException("Scope key must be a UUID or String");
            }
        };
    }

    public static String formatScopeId(Object ownerKey) {
        return Objects.requireNonNull(ownerKey, "ownerKey").toString();
    }

    private static @Nullable UUID tryParseCanonicalUuid(String raw) {
        if (raw.length() != 36 || raw.charAt(8) != '-' || raw.charAt(13) != '-'
                || raw.charAt(18) != '-' || raw.charAt(23) != '-') {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }
}
