package com.aether.advancement.event;

import com.aether.advancement.model.AdvancementNodeDef;
import com.aether.trigger.scope.ScopeType;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

public final class AdvancementProgressEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();

    private final @Nullable Player player;
    private final AdvancementNodeDef node;
    private final ScopeType ownerType;
    private final Object ownerKey;
    private final int objectiveIndex;
    private final double previousValue;
    private final double newValue;
    private final double target;

    public AdvancementProgressEvent(@Nullable Player player, AdvancementNodeDef node, ScopeType ownerType,
                                    Object ownerKey, int objectiveIndex, double previousValue,
                                    double newValue, double target) {
        this(player, node, ownerType, ownerKey, objectiveIndex, previousValue, newValue, target, false);
    }

    public AdvancementProgressEvent(@Nullable Player player, AdvancementNodeDef node, ScopeType ownerType,
                                    Object ownerKey, int objectiveIndex, double previousValue,
                                    double newValue, double target, boolean isAsync) {
        super(isAsync);
        this.player = player;
        this.node = Objects.requireNonNull(node, "node");
        this.ownerType = Objects.requireNonNull(ownerType, "ownerType");
        this.ownerKey = Objects.requireNonNull(ownerKey, "ownerKey");
        this.objectiveIndex = objectiveIndex;
        this.previousValue = previousValue;
        this.newValue = newValue;
        this.target = target;
    }

    public @Nullable Player player() { return player; }
    public AdvancementNodeDef node() { return node; }
    public ScopeType ownerType() { return ownerType; }
    public Object ownerKey() { return ownerKey; }
    public int objectiveIndex() { return objectiveIndex; }
    public double previousValue() { return previousValue; }
    public double newValue() { return newValue; }
    public double target() { return target; }

    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
