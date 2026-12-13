package com.aether.advancement.event;

import com.aether.advancement.delivery.DeliveryResult;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.Objects;

public final class AdvancementRewardClaimEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final String nodeId;
    private final String claimScope;
    private final Object claimerKey;
    private final DeliveryResult deliveryResult;

    public AdvancementRewardClaimEvent(Player player, String nodeId, String claimScope,
                                       Object claimerKey, DeliveryResult deliveryResult) {
        this(player, nodeId, claimScope, claimerKey, deliveryResult, false);
    }

    public AdvancementRewardClaimEvent(Player player, String nodeId, String claimScope,
                                       Object claimerKey, DeliveryResult deliveryResult, boolean isAsync) {
        super(isAsync);
        this.player = Objects.requireNonNull(player, "player");
        this.nodeId = Objects.requireNonNull(nodeId, "nodeId");
        this.claimScope = Objects.requireNonNull(claimScope, "claimScope");
        this.claimerKey = Objects.requireNonNull(claimerKey, "claimerKey");
        this.deliveryResult = Objects.requireNonNull(deliveryResult, "deliveryResult");
    }

    public Player player() { return player; }
    public String nodeId() { return nodeId; }
    public String claimScope() { return claimScope; }
    public Object claimerKey() { return claimerKey; }
    public DeliveryResult deliveryResult() { return deliveryResult; }

    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
