package com.aether.economy;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.UUID;

public final class IslandBankSpaceFreedEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final UUID islandId;

    public IslandBankSpaceFreedEvent(UUID islandId) {
        super(true);
        this.islandId = islandId;
    }

    public UUID islandId() { return islandId; }
    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
