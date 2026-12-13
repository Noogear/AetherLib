package com.aether.advancement.model;

import com.aether.action.ConditionExpr;
import com.aether.action.ReactionPlan;
import com.aether.advancement.layout.TreeLayoutEngine.Position;
import com.aether.trigger.scope.ScopeType;

import java.util.Objects;

public final class AdvancementTabDef {
    private final String id;
    private final String ownerPlugin;
    private final String title;
    private final String icon;
    private final String background;
    private final int order;
    private final boolean discoverOnTrigger;
    private final ScopeType defaultScope;
    private final AdvancementNodeDef.Visibility defaultVisibility;
    private final Position spacing;
    private final String tabHint;
    private final boolean enabled;
    private final String permission;
    private final ConditionExpr requirements;
    private final ReactionPlan rewards;
    private final String rootPacketId;
    private final String claimKey;

    public AdvancementTabDef(String id, String ownerPlugin, String title, String icon, String background,
                             int order, boolean discoverOnTrigger, ScopeType defaultScope,
                             AdvancementNodeDef.Visibility defaultVisibility, Position spacing, String tabHint,
                             boolean enabled, String permission, ConditionExpr requirements, ReactionPlan rewards) {
        this.id = Objects.requireNonNull(id, "id");
        this.ownerPlugin = Objects.requireNonNull(ownerPlugin, "ownerPlugin");
        this.title = title == null ? id : title;
        this.icon = icon == null ? "book" : icon;
        this.background = background == null ? "minecraft:textures/block/stone.png" : background;
        this.order = order;
        this.discoverOnTrigger = discoverOnTrigger;
        this.defaultScope = Objects.requireNonNull(defaultScope, "defaultScope");
        this.defaultVisibility = Objects.requireNonNull(defaultVisibility, "defaultVisibility");
        this.spacing = Objects.requireNonNull(spacing, "spacing");
        this.tabHint = tabHint == null ? "" : tabHint;
        this.enabled = enabled;
        this.permission = permission == null ? "" : permission;
        this.requirements = requirements == null ? ConditionExpr.ALWAYS_TRUE : requirements;
        this.rewards = rewards == null ? ReactionPlan.EMPTY : rewards;
        this.rootPacketId = "aether:adv_tab/" + id.replace(':', '/');
        this.claimKey = "tab:" + id;
    }

    public String id() { return id; }
    public String ownerPlugin() { return ownerPlugin; }
    public String title() { return title; }
    public String icon() { return icon; }
    public String background() { return background; }
    public int order() { return order; }
    public boolean discoverOnTrigger() { return discoverOnTrigger; }
    public ScopeType defaultScope() { return defaultScope; }
    public AdvancementNodeDef.Visibility defaultVisibility() { return defaultVisibility; }
    public Position spacing() { return spacing; }
    public String tabHint() { return tabHint; }
    public boolean enabled() { return enabled; }
    public String permission() { return permission; }
    public ConditionExpr requirements() { return requirements; }
    public ReactionPlan rewards() { return rewards; }
    public String rootPacketId() { return rootPacketId; }
    public String claimKey() { return claimKey; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof AdvancementTabDef that)) return false;
        return order == that.order
                && discoverOnTrigger == that.discoverOnTrigger
                && enabled == that.enabled
                && id.equals(that.id)
                && ownerPlugin.equals(that.ownerPlugin)
                && title.equals(that.title)
                && icon.equals(that.icon)
                && background.equals(that.background)
                && defaultScope == that.defaultScope
                && defaultVisibility == that.defaultVisibility
                && spacing.equals(that.spacing)
                && tabHint.equals(that.tabHint)
                && permission.equals(that.permission)
                && requirements.equals(that.requirements)
                && rewards.equals(that.rewards);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, ownerPlugin, order, defaultScope, enabled);
    }

    @Override
    public String toString() {
        return "AdvancementTabDef[id=" + id + ", ownerPlugin=" + ownerPlugin + ", enabled=" + enabled + "]";
    }
}
