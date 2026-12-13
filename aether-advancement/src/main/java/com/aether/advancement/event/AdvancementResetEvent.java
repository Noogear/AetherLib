package com.aether.advancement.event;

import com.aether.advancement.model.ResetOptions;
import com.aether.runtime.PaperRuntime;
import com.aether.trigger.scope.ScopeType;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

import java.util.Objects;

public final class AdvancementResetEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();

    private final ScopeType scopeType;
    private final Object scopeKey;
    private final ResetOptions options;

    public AdvancementResetEvent(ScopeType scopeType, Object scopeKey, ResetOptions options) {
        this(scopeType, scopeKey, options, PaperRuntime.isCurrentThreadAsync());
    }

    public AdvancementResetEvent(ScopeType scopeType, Object scopeKey, ResetOptions options, boolean isAsync) {
        super(isAsync);
        this.scopeType = Objects.requireNonNull(scopeType, "scopeType");
        this.scopeKey = Objects.requireNonNull(scopeKey, "scopeKey");
        this.options = Objects.requireNonNull(options, "options");
    }

    public ScopeType scopeType() { return scopeType; }
    public Object scopeKey() { return scopeKey; }
    public ResetOptions options() { return options; }

    @Override public HandlerList getHandlers() { return HANDLERS; }
    public static HandlerList getHandlerList() { return HANDLERS; }
}
