package com.aether.trigger.scope;

import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.UUID;

/**
 * Scope membership SPI. Scope keys use canonical objects: {@link UUID} for {@link ScopeType#PLAYER}
 * and UUID-backed {@link ScopeType#ISLAND}/{@link ScopeType#TEAM} scopes, {@code "global"} for
 * {@link ScopeType#SERVER}, and {@link String} only for non-UUID external domains.
 */
public interface ScopeProvider {
    ScopeType scopeType();

    @Nullable Object resolveScopeKey(UUID playerId);

    Collection<UUID> onlineMembers(Object scopeKey);

    default String displayName(Object scopeKey) {
        return scopeKey.toString();
    }
}
