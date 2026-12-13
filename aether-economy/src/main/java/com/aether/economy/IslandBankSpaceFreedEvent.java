package com.aether.economy;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

public final class IslandBankSpaceFreedEvent extends TreasurySpaceFreedEvent {
    private static final HandlerList HANDLERS = new HandlerList();

    public IslandBankSpaceFreedEvent(UUID islandId) {
        super(islandId);
    }

    public UUID islandId() { return treasuryId(); }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
