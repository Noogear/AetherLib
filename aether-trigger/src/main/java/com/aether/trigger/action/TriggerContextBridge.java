package com.aether.trigger.action;

import com.aether.action.ActionResult;
import com.aether.action.EvalContext;
import com.aether.runtime.TypedKey;
import com.aether.trigger.bus.TriggerBus;
import com.aether.trigger.bus.TriggerSignal;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.state.ScopedStateStore;
import com.aether.trigger.variable.VariableRegistry;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Variable/state/target context enrichment and {@link TriggerBus.ContextBridge} implementation
 * extracted from {@link TriggerActionLibrary}.
 */
final class TriggerContextBridge implements TriggerBus.ContextBridge {

    private final ScopeRegistry scopes;
    private final Supplier<@Nullable ScopedStateStore> state;
    private final VariableRegistry variables;
    private final TriggerActionCaches caches;

    TriggerContextBridge(
            ScopeRegistry scopes,
            Supplier<@Nullable ScopedStateStore> state,
            VariableRegistry variables,
            TriggerActionCaches caches
    ) {
        this.scopes = scopes;
        this.state = state;
        this.variables = variables;
        this.caches = caches;
    }

    EvalContext enrich(EvalContext delegate) {
        return new EvalContext() {
            @Override public @Nullable Player player() { return delegate.player(); }
            @Override public @Nullable Plugin plugin() { return delegate.plugin(); }
            @Override public Locale locale() { return delegate.locale(); }
            @Override public Map<String, String> variables() { return delegate.variables(); }
            @Override public boolean hasContextTag(String tag) { return delegate.hasContextTag(tag); }
            @Override public <T> @Nullable T attachment(TypedKey<T> key) { return delegate.attachment(key); }
            @Override public Map<TypedKey<?>, Object> attachments() { return delegate.attachments(); }
            @Override public TagResolver tagResolver() { return delegate.tagResolver(); }
            @Override public void scheduleReactionContinuation(long ticks, Runnable resume) {
                delegate.scheduleReactionContinuation(ticks, resume);
            }
            @Override public boolean handleTrailingReactionDelay() { return delegate.handleTrailingReactionDelay(); }
            @Override public void onDeferredReactionComplete(ActionResult result) {
                delegate.onDeferredReactionComplete(result);
            }
            @Override public @Nullable Component resolveLangKey(String key, TagResolver... resolvers) {
                return delegate.resolveLangKey(key, resolvers);
            }
            @Override public @Nullable Component renderComponent(String raw) {
                return delegate.renderComponent(raw);
            }
            @Override public boolean playSound(String rawSpec) { return delegate.playSound(rawSpec); }
            @Override public @Nullable ActionResult dispatchCommand(String rawPayload, boolean console) {
                return delegate.dispatchCommand(rawPayload, console);
            }

            @Override
            public @Nullable Object rawVariable(String key) {
                if (key.startsWith("target:")) {
                    var target = attachment(TriggerSignal.TARGET);
                    if (target == null) return null;
                    String subject = key.substring(7);
                    if ("uuid".equals(subject)) return target.getUniqueId().toString();
                    if ("player".equals(subject) && target instanceof Player p) return p.getName();
                    if (Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(target)) return null;
                    return resolveTargetRaw(plugin(), target, subject);
                }
                if (key.startsWith("var:")) return resolveStateRaw(player(), key.substring(4));
                Object local = delegate.rawVariable(key);
                return local != null ? local : (key.indexOf(':') > 0 ? variables.resolveRaw(this, key) : null);
            }

            @Override
            public double numericVariable(String key) {
                if (key.startsWith("target:")) {
                    var target = attachment(TriggerSignal.TARGET);
                    if (target == null || (Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(target))) {
                        return Double.NaN;
                    }
                    return resolveTargetNumeric(plugin(), target, key.substring(7));
                }
                if (key.startsWith("var:")) return resolveStateNumber(player(), key.substring(4));
                return delegate.numericVariable(key);
            }

            @Override
            public @Nullable Boolean boolVariable(String key) {
                if (key.startsWith("target:")) {
                    var target = attachment(TriggerSignal.TARGET);
                    if (target == null || (Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(target))) {
                        return null;
                    }
                    return resolveTargetBool(plugin(), target, key.substring(7));
                }
                if (key.startsWith("var:")) return resolveStateFlag(player(), key.substring(4));
                return delegate.boolVariable(key);
            }

            @Override
            public @Nullable String variable(String key) {
                if (key.startsWith("target:")) {
                    var target = attachment(TriggerSignal.TARGET);
                    if (target == null) return null;
                    String subject = key.substring(7);
                    if ("uuid".equals(subject)) return target.getUniqueId().toString();
                    if ("player".equals(subject) && target instanceof Player p) return p.getName();
                    if (Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(target)) return null;
                    return resolveTargetString(plugin(), target, subject);
                }
                if (key.startsWith("var:")) return resolveStateString(player(), key.substring(4));
                String local = delegate.variable(key);
                return local != null ? local : (key.indexOf(':') > 0 ? variables.resolve(this, key) : null);
            }
        };
    }

    private @Nullable ScopedStateStore.Value readState(@Nullable Player actor, String key) {
        ScopedStateStore store = state.get();
        if (store == null) return null;
        var parsed = caches.cachedStateKey(key);
        if (parsed == null) return null;
        try {
            return store.get(parsed.resolve(actor, scopes));
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    @Override
    public @Nullable String resolveStateString(@Nullable Player actor, String key) {
        ScopedStateStore.Value v = readState(actor, key);
        return v == null ? null : v.display();
    }

    @Override
    public @Nullable Object resolveStateRaw(@Nullable Player actor, String key) {
        ScopedStateStore.Value v = readState(actor, key);
        if (v == null) return null;
        return switch (v.kind()) {
            case FLAG -> v.number() != 0 ? Boolean.TRUE : Boolean.FALSE;
            case NUMBER -> v.number();
            case STRING -> v.text();
        };
    }

    @Override
    public double resolveStateNumber(@Nullable Player actor, String key) {
        ScopedStateStore store = state.get();
        if (store == null) return Double.NaN;
        var parsed = caches.cachedStateKey(key);
        if (parsed == null) return Double.NaN;
        try { return store.getNumber(parsed.resolve(actor, scopes)); }
        catch (IllegalArgumentException invalid) { return Double.NaN; }
    }

    @Override
    public @Nullable Boolean resolveStateFlag(@Nullable Player actor, String key) {
        ScopedStateStore store = state.get();
        if (store == null) return null;
        var parsed = caches.cachedStateKey(key);
        if (parsed == null) return null;
        try { return store.getFlag(parsed.resolve(actor, scopes)); }
        catch (IllegalArgumentException invalid) { return null; }
    }

    @Override
    public @Nullable String resolveNamespaceString(EvalContext context, String token) {
        return variables.resolve(context, token);
    }

    @Override
    public @Nullable Object resolveNamespaceRaw(EvalContext context, String token) {
        return variables.resolveRaw(context, token);
    }

    private EvalContext targetContext(@Nullable Plugin plugin, LivingEntity target) {
        return enrich(EvalContext.of(plugin, target instanceof Player p ? p : null));
    }

    @Override
    public @Nullable String resolveTargetString(@Nullable Plugin plugin, LivingEntity target, String subject) {
        return targetContext(plugin, target).resolveVariable(subject);
    }

    @Override
    public @Nullable Object resolveTargetRaw(@Nullable Plugin plugin, LivingEntity target, String subject) {
        return targetContext(plugin, target).rawVariable(subject);
    }

    @Override
    public double resolveTargetNumeric(@Nullable Plugin plugin, LivingEntity target, String subject) {
        return targetContext(plugin, target).numericVariable(subject);
    }

    @Override
    public @Nullable Boolean resolveTargetBool(@Nullable Plugin plugin, LivingEntity target, String subject) {
        return targetContext(plugin, target).boolVariable(subject);
    }
}
