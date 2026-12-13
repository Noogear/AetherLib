package com.aether.advancement.scope;

import com.aether.trigger.scope.ScopeType;

import java.util.UUID;

public interface TeamAdvancementPolicy {
    ScopeType scopeType();
    boolean canClaimTeamReward(UUID playerId, Object scopeKey);
    long memberJoinedAtMs(Object scopeKey, UUID playerId);
    default boolean canContribute(UUID playerId, Object scopeKey) { return true; }
    default double onlineRatio(Object scopeKey) { return 1.0; }
}
