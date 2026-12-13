package com.aether.advancement.delivery;

import com.aether.action.EvalContext;
import com.aether.action.ReactionPlan;
import com.aether.trigger.scope.ScopeType;
import com.aether.trigger.state.ScopedStateStore;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record DeliveryRequest(
        UUID playerId,
        ScopeType ownerType,
        Object ownerKey,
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
        Objects.requireNonNull(ownerType, "ownerType");
        ownerKey = ScopedStateStore.normalizeScopeKey(ownerType, ownerKey);
        Objects.requireNonNull(reactionPlan, "reactionPlan");
        Objects.requireNonNull(context, "context");
        itemPreview = itemPreview == null ? List.of() : itemPreview.stream().map(ItemStack::clone).toList();
        displays = displays == null ? List.of() : List.copyOf(displays);
        if (title == null && titleComponent != null) {
            title = PlainTextComponentSerializer.plainText().serialize(titleComponent);
        }
    }

    public DeliveryRequest(UUID playerId, ScopeType ownerType, Object ownerKey,
                           @Nullable String sourceType, @Nullable String sourceId, @Nullable String title,
                           ReactionPlan reactionPlan, List<ItemStack> itemPreview,
                           List<RewardDisplay> displays, EvalContext context) {
        this(playerId, ownerType, ownerKey, sourceType, sourceId, title, null, reactionPlan, itemPreview, displays, context);
    }

    public DeliveryRequest(UUID playerId, ScopeType ownerType, Object ownerKey,
                           @Nullable String sourceType, @Nullable String sourceId, @Nullable Component titleComponent,
                           ReactionPlan reactionPlan, List<ItemStack> itemPreview,
                           List<RewardDisplay> displays, EvalContext context) {
        this(playerId, ownerType, ownerKey, sourceType, sourceId, null, titleComponent, reactionPlan, itemPreview, displays, context);
    }

    public String scopeId() {
        return ScopedStateStore.formatScopeKey(ownerKey);
    }
}
