package com.aether.trigger.bus;

import com.aether.common.cooldown.CooldownManager;
import com.aether.trigger.scope.ScopeRegistry;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

public final class TriggerDispatcher {
    private static final UUID SERVER = new UUID(0L, 0L);
    private final TriggerBus bus;
    private final ScopeRegistry scopes;
    private final CooldownManager cooldown = new CooldownManager();
    private final Cache<Object, UUID> scopeUuidCache = Caffeine.newBuilder().maximumSize(8_192).build();

    public TriggerDispatcher(TriggerBus bus, ScopeRegistry scopes) {
        this.bus = bus;
        this.scopes = scopes;
    }

    public TriggerBus.Subscription bind(@Nullable Plugin owner, TriggerHandler handler) {
        if (!bus.isRegistered(handler.triggerId())) {
            throw new IllegalArgumentException("Unregistered trigger: " + handler.triggerId());
        }
        String cooldownId = handler.cooldownMillis() == 0 ? null : UUID.randomUUID().toString();
        return bus.subscribe(owner, handler.triggerId(), handler.options(), signal -> {
            var context = signal.context(owner);
            if (!handler.filter().test(context)) {
                bus.debugger().observe(signal, "filter");
                return;
            }
            if (!handler.antiAbuse().allows(signal)) {
                bus.debugger().observe(signal, "anti-abuse");
                return;
            }
            if (!handler.requirement().test(context)) {
                bus.debugger().observe(signal, "condition");
                return;
            }
            if (cooldownId != null) {
                UUID subject = subject(handler, signal);
                if (subject == null || !cooldown.tryAcquire(subject, cooldownId, handler.cooldownMillis())) {
                    bus.debugger().observe(signal, "cooldown");
                    return;
                }
            }
            var result = handler.actions().execute(context);
            bus.debugger().observe(signal, result.getClass().getSimpleName());
        });
    }

    private @Nullable UUID subject(TriggerHandler handler, TriggerSignal signal) {
        var actor = signal.actor();
        return switch (handler.cooldownScope()) {
            case SERVER -> SERVER;
            case PLAYER -> actor == null ? null : actor.getUniqueId();
            case ISLAND, TEAM -> {
                Object scopeKey = actor == null ? null : scopes.resolveScopeKey(handler.cooldownScope(), actor.getUniqueId());
                if (scopeKey == null) yield null;
                if (scopeKey instanceof UUID uuid) yield uuid;
                yield scopeUuidCache.get(scopeKey, k -> UUID.nameUUIDFromBytes(k.toString().getBytes(StandardCharsets.UTF_8)));
            }
        };
    }
}
