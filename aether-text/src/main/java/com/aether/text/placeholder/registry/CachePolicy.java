package com.aether.text.placeholder.registry;

import java.util.Objects;
import java.util.concurrent.TimeUnit;

public record CachePolicy(Scope scope, long ttlMs) {
    public enum Scope { NONE, GLOBAL, GROUP, PLAYER, RELATIONAL }

    private static final CachePolicy NONE = new CachePolicy(Scope.NONE, 0);

    public CachePolicy {
        Objects.requireNonNull(scope);
        if (scope == Scope.NONE ? ttlMs != 0 : ttlMs <= 0) {
            throw new IllegalArgumentException("Invalid placeholder cache TTL: " + ttlMs);
        }
    }

    public static CachePolicy none() { return NONE; }
    public static CachePolicy global(long ttlMs) { return new CachePolicy(Scope.GLOBAL, ttlMs); }
    public static CachePolicy group(long ttlMs) { return new CachePolicy(Scope.GROUP, ttlMs); }
    public static CachePolicy player(long ttlMs) { return new CachePolicy(Scope.PLAYER, ttlMs); }
    public static CachePolicy relational(long ttlMs) { return new CachePolicy(Scope.RELATIONAL, ttlMs); }

    long ttlNanos() {
        return TimeUnit.MILLISECONDS.toNanos(ttlMs);
    }
}
