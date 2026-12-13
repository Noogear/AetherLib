package com.aether.advancement.event;

import com.aether.advancement.model.AdvancementTabDef;
import com.aether.trigger.scope.ScopeType;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

public final class AdvancementTabCompleteEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();

    private final @Nullable Player player;
    private final AdvancementTabDef tab;
    private final ScopeType ownerType;
    private final Object ownerKey;

    public AdvancementTabCompleteEvent(@Nullable Player player, AdvancementTabDef tab,
                                       ScopeType ownerType, Object ownerKey) {
        this(player, tab, ownerType, ownerKey, false);
    }

    public AdvancementTabCompleteEvent(@Nullable Player player, AdvancementTabDef tab,
                                       ScopeType ownerType, Object ownerKey, boolean isAsync) {
        super(isAsync);
        this.player = player;
        this.tab = Objects.requireNonNull(tab, "tab");
        this.ownerType = Objects.requireNonNull(ownerType, "ownerType");
        this.ownerKey = Objects.requireNonNull(ownerKey, "ownerKey");
    }

    public @Nullable Player player() { return player; }
    public AdvancementTabDef tab() { return tab; }
    public ScopeType ownerType() { return ownerType; }
    public Object ownerKey() { return ownerKey; }

    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
