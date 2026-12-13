package com.aether.advancement.event;

import com.aether.advancement.model.AdvancementNodeDef;
import com.aether.trigger.scope.ScopeType;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

public final class AdvancementCompleteEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();

    private final @Nullable Player player;
    private final AdvancementNodeDef node;
    private final ScopeType ownerType;
    private final Object ownerKey;
    private final boolean firstClear;

    public AdvancementCompleteEvent(@Nullable Player player, AdvancementNodeDef node, ScopeType ownerType,
                                    Object ownerKey, boolean firstClear) {
        this(player, node, ownerType, ownerKey, firstClear, false);
    }

    public AdvancementCompleteEvent(@Nullable Player player, AdvancementNodeDef node, ScopeType ownerType,
                                    Object ownerKey, boolean firstClear, boolean isAsync) {
        super(isAsync);
        this.player = player;
        this.node = Objects.requireNonNull(node, "node");
        this.ownerType = Objects.requireNonNull(ownerType, "ownerType");
        this.ownerKey = Objects.requireNonNull(ownerKey, "ownerKey");
        this.firstClear = firstClear;
    }

    public @Nullable Player player() { return player; }
    public AdvancementNodeDef node() { return node; }
    public ScopeType ownerType() { return ownerType; }
    public Object ownerKey() { return ownerKey; }
    public boolean firstClear() { return firstClear; }

    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
