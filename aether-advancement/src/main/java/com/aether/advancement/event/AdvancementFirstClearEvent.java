package com.aether.advancement.event;

import com.aether.advancement.model.AdvancementNodeDef;
import com.aether.advancement.model.FirstClearRecord;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

public final class AdvancementFirstClearEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();

    private final @Nullable Player player;
    private final AdvancementNodeDef node;
    private final FirstClearRecord record;

    public AdvancementFirstClearEvent(@Nullable Player player, AdvancementNodeDef node, FirstClearRecord record) {
        this(player, node, record, false);
    }

    public AdvancementFirstClearEvent(@Nullable Player player, AdvancementNodeDef node, FirstClearRecord record, boolean isAsync) {
        super(isAsync);
        this.player = player;
        this.node = Objects.requireNonNull(node, "node");
        this.record = Objects.requireNonNull(record, "record");
    }

    public @Nullable Player player() { return player; }
    public AdvancementNodeDef node() { return node; }
    public FirstClearRecord record() { return record; }

    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
