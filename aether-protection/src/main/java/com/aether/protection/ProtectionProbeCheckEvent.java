package com.aether.protection;

import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

/**
 * Lifecycle notification fired around synthetic protection probes when at least one listener
 * is registered. Inspired by QuickShop-Hikari's {@code ShopProtectionCheckEvent}, this allows
 * anti-cheat, skill, or logging plugins to recognise and ignore synthetic probe events cleanly.
 */
public final class ProtectionProbeCheckEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    public enum Phase {
        BEGIN,
        END
    }

    private final Player player;
    private final Location location;
    private final ProtectionAction action;
    private final Phase phase;
    private final Event probeEvent;

    public ProtectionProbeCheckEvent(
        Player player,
        Location location,
        ProtectionAction action,
        Phase phase,
        Event probeEvent
    ) {
        this.player = player;
        this.location = location;
        this.action = action;
        this.phase = phase;
        this.probeEvent = probeEvent;
    }

    public Player getPlayer() {
        return player;
    }

    public Location getLocation() {
        return location;
    }

    public ProtectionAction getAction() {
        return action;
    }

    public Phase getPhase() {
        return phase;
    }

    public Event getProbeEvent() {
        return probeEvent;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static @NotNull HandlerList getHandlerList() {
        return HANDLERS;
    }
}
