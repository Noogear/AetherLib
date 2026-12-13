package com.aether.trigger.bus;

import com.aether.action.EvalContext;
import com.aether.runtime.TypedKey;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.trigger.TriggerService;
import org.bukkit.Bukkit;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Immutable thread-safe {@link TriggerSignal} suitable for explicit publishing, snapshots,
 * debugging observations, and Folia cross-region hops (carrying recursion {@code depth}).
 */
public record FrozenSignal(
        String triggerId,
        int triggerSlot,
        @Nullable Player actor,
        @Nullable LivingEntity target,
        Map<String, String> variables,
        Set<String> contextTags,
        Map<TypedKey<?>, Object> attachments,
        double amount,
        @Nullable Plugin plugin,
        @Nullable TriggerBus.ContextBridge bridge,
        byte depth
) implements TriggerSignal {

    public FrozenSignal {
        TriggerBus.validateId(triggerId);
        variables = variables == null || variables.isEmpty() ? Map.of() : Map.copyOf(variables);
        contextTags = contextTags == null || contextTags.isEmpty() ? Set.of() : Set.copyOf(contextTags);
        attachments = attachments == null || attachments.isEmpty() ? Map.of() : Map.copyOf(attachments);
        if (!Double.isFinite(amount) || amount < 0.0) {
            throw new IllegalArgumentException("Signal amount must be nonnegative and finite");
        }
    }

    public FrozenSignal(
            String triggerId,
            int triggerSlot,
            @Nullable Player actor,
            @Nullable LivingEntity target,
            Map<String, String> variables,
            Set<String> contextTags,
            Map<TypedKey<?>, Object> attachments,
            double amount
    ) {
        this(triggerId, triggerSlot, actor, target, variables, contextTags, attachments, amount, null, null, (byte) 0);
    }

    FrozenSignal withDispatchContext(int slot, @Nullable Plugin host, @Nullable TriggerBus.ContextBridge ctxBridge,
                                     @Nullable EventMutation mutation) {
        if (mutation == null && slot == this.triggerSlot && host == this.plugin && ctxBridge == this.bridge) {
            return this;
        }
        Map<TypedKey<?>, Object> atts = attachments;
        if (mutation != null) {
            var extra = new HashMap<TypedKey<?>, Object>(attachments);
            extra.put(EventMutation.KEY, mutation);
            atts = extra;
        }
        return new FrozenSignal(triggerId, slot, actor, target, variables, contextTags, atts, amount,
                this.plugin != null ? this.plugin : host, this.bridge != null ? this.bridge : ctxBridge, depth);
    }

    FrozenSignal withDepth(byte nextDepth) {
        var safe = stripUnsafeAttachments(attachments, true);
        return new FrozenSignal(triggerId, triggerSlot, actor, target, variables, contextTags, safe, amount,
                plugin, bridge, nextDepth);
    }

    @Override
    public @Nullable Player player() {
        return actor;
    }

    @Override
    public @Nullable Plugin plugin() {
        return plugin != null ? plugin : TriggerSignal.super.plugin();
    }

    @Override
    public @Nullable Object rawEvent() {
        return null;
    }

    @Override
    public boolean hasContextTag(String tag) {
        if (tag == null || contextTags.isEmpty()) return false;
        return contextTags.contains(tag.trim().toLowerCase(Locale.ROOT));
    }

    @Override
    public <T> @Nullable T attachment(TypedKey<T> key) {
        if (key == TARGET && target != null) {
            return key.type().cast(target);
        }
        Object raw = attachments.get(key);
        return raw != null && key.type().isInstance(raw) ? key.type().cast(raw) : null;
    }

    @Override
    public @Nullable Object rawVariable(String key) {
        if (key.startsWith("target:")) {
            return MutableSignal.resolveTargetRaw(plugin(), bridge, target, key.substring(7));
        }
        if (key.startsWith("var:")) {
            return bridge != null ? bridge.resolveStateRaw(actor, key.substring(4)) : null;
        }
        String local = variables.get(key);
        if (local != null) return local;
        return bridge != null && key.indexOf(':') > 0 ? bridge.resolveNamespaceRaw(this, key) : null;
    }

    @Override
    public double numericVariable(String key) {
        if (key.startsWith("target:")) {
            return MutableSignal.resolveTargetNumeric(plugin(), bridge, target, key.substring(7));
        }
        if (key.startsWith("var:")) {
            return bridge != null ? bridge.resolveStateNumber(actor, key.substring(4)) : Double.NaN;
        }
        return Double.NaN;
    }

    @Override
    public @Nullable Boolean boolVariable(String key) {
        if (key.startsWith("target:")) {
            return MutableSignal.resolveTargetBool(plugin(), bridge, target, key.substring(7));
        }
        if (key.startsWith("var:")) {
            return bridge != null ? bridge.resolveStateFlag(actor, key.substring(4)) : null;
        }
        return null;
    }

    @Override
    public @Nullable String variable(String key) {
        if (key.startsWith("target:")) {
            return MutableSignal.resolveTargetString(plugin(), bridge, target, key.substring(7));
        }
        if (key.startsWith("var:")) {
            return bridge != null ? bridge.resolveStateString(actor, key.substring(4)) : null;
        }
        String local = variables.get(key);
        if (local != null) return local;
        return bridge != null && key.indexOf(':') > 0 ? bridge.resolveNamespaceString(this, key) : null;
    }

    @Override
    public TriggerSignal snapshot() {
        return snapshot(null);
    }

    @Override
    public TriggerSignal snapshot(@Nullable Set<String> referencedKeys) {
        boolean filterVars = referencedKeys != null;
        boolean includeItem = !filterVars || referencedKeys.contains("item");
        if (!filterVars && !attachments.containsKey(EventMutation.KEY) && !attachments.containsKey(ITEM)) {
            return this;
        }
        Map<String, String> vars = variables;
        if (filterVars && !variables.isEmpty()) {
            var filtered = new HashMap<String, String>(Math.min(variables.size(), referencedKeys.size()));
            for (String key : referencedKeys) {
                String value = variables.get(key);
                if (value != null) filtered.put(key, value);
            }
            vars = filtered;
        }
        Map<TypedKey<?>, Object> safeAtts = stripUnsafeAttachments(attachments, includeItem);
        return new FrozenSignal(triggerId, triggerSlot, actor, target, vars, contextTags, safeAtts, amount,
                plugin, bridge, (byte) 0);
    }

    @Override
    public EvalContext context(@Nullable Plugin owner) {
        if (bridge != null && (owner == null || owner == plugin)) {
            return this;
        }
        Plugin resolved = owner != null ? owner : plugin;
        if (resolved != null && Bukkit.getServer() != null) {
            var service = AetherServiceHub.forPlugin(resolved).findEngine(TriggerService.class);
            if (service != null) {
                return service.actions().enrich(this);
            }
        }
        return this;
    }

    private static Map<TypedKey<?>, Object> stripUnsafeAttachments(Map<TypedKey<?>, Object> source, boolean includeItem) {
        if (source.isEmpty()) return Map.of();
        var safe = new HashMap<TypedKey<?>, Object>(source.size());
        for (var entry : source.entrySet()) {
            TypedKey<?> key = entry.getKey();
            if (key == EventMutation.KEY) continue;
            if (key == ITEM) {
                if (includeItem && entry.getValue() instanceof ItemStack stack) {
                    safe.put(ITEM, stack.clone());
                }
                continue;
            }
            safe.put(key, entry.getValue());
        }
        return safe;
    }
}
