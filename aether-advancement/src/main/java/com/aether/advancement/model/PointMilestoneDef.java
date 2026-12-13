package com.aether.advancement.model;

import com.aether.action.ReactionPlan;

import java.util.Objects;

public final class PointMilestoneDef {
    private final int points;
    private final String title;
    private final AdvancementNodeDef.ClaimMode claimMode;
    private final String overflowChannel;
    private final ReactionPlan rewards;
    private final String claimKey;

    public PointMilestoneDef(int points, String title, AdvancementNodeDef.ClaimMode claimMode,
                             String overflowChannel, ReactionPlan rewards) {
        if (points <= 0) throw new IllegalArgumentException("Milestone points must be positive");
        this.points = points;
        this.title = title == null ? "" : title;
        this.claimMode = Objects.requireNonNull(claimMode, "claimMode");
        this.overflowChannel = overflowChannel == null ? "claim_box" : overflowChannel;
        this.rewards = Objects.requireNonNull(rewards, "rewards");
        this.claimKey = "milestone:" + points;
    }

    public int points() { return points; }
    public String title() { return title; }
    public AdvancementNodeDef.ClaimMode claimMode() { return claimMode; }
    public String overflowChannel() { return overflowChannel; }
    public ReactionPlan rewards() { return rewards; }
    public String claimKey() { return claimKey; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PointMilestoneDef that)) return false;
        return points == that.points
                && title.equals(that.title)
                && claimMode == that.claimMode
                && overflowChannel.equals(that.overflowChannel)
                && rewards.equals(that.rewards);
    }

    @Override
    public int hashCode() {
        return Objects.hash(points, title, claimMode, overflowChannel, rewards);
    }

    @Override
    public String toString() {
        return "PointMilestoneDef[points=" + points + ", title=" + title + ", claimMode=" + claimMode + "]";
    }
}
