package com.aether.trigger.bus;

import com.aether.action.EvalContext;
import com.aether.runtime.TypedKey;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Set;

/**
 * Trigger event payload directly implementing {@link EvalContext} so synchronous dispatch requires
 * no intermediate wrapper allocations. Do not retain a {@link MutableSignal} instance beyond the
 * subscriber callback; call {@link #snapshot()} or {@link #snapshot(Set)} when escaping the thread/tick.
 */
public sealed interface TriggerSignal extends EvalContext permits MutableSignal, FrozenSignal {
    String OBJECTIVE = "aether.objective";
    TypedKey<Material> BLOCK = TypedKey.of("trigger.block", Material.class);
    TypedKey<ItemStack> ITEM = TypedKey.of("trigger.item", ItemStack.class);
    TypedKey<EntityType> ENTITY = TypedKey.of("trigger.entity", EntityType.class);
    TypedKey<LivingEntity> TARGET = TypedKey.of("trigger.target", LivingEntity.class);

    String triggerId();

    int triggerSlot();

    @Nullable Player actor();

    @Nullable LivingEntity target();

    double amount();

    @Nullable Object rawEvent();

    @Override
    Map<String, String> variables();

    Set<String> contextTags();

    @Override
    Map<TypedKey<?>, Object> attachments();

    /** Produces an immutable thread-safe snapshot containing all available facts without {@link EventMutation}. */
    TriggerSignal snapshot();

    /**
     * Produces an immutable thread-safe snapshot capturing only {@code referencedKeys}
     * (or all exposed keys when {@code referencedKeys == null}) without {@link EventMutation}.
     */
    TriggerSignal snapshot(@Nullable Set<String> referencedKeys);

    /** Returns an {@link EvalContext} view of this signal bound to {@code plugin} when needed. */
    default EvalContext context(@Nullable Plugin plugin) {
        return this;
    }

    static FrozenSignal of(String triggerId, @Nullable Player actor, Map<String, String> variables, double amount) {
        return new FrozenSignal(triggerId, -1, actor, null, variables, Set.of(), Map.of(), amount);
    }

    static FrozenSignal of(String triggerId, @Nullable Player actor, @Nullable LivingEntity target,
                           Map<String, String> variables, double amount) {
        return new FrozenSignal(triggerId, -1, actor, target, variables, Set.of(), Map.of(), amount);
    }

    static FrozenSignal of(String triggerId, @Nullable Player actor, @Nullable LivingEntity target,
                           Map<String, String> variables, Set<String> contextTags,
                           Map<TypedKey<?>, Object> attachments, double amount) {
        return new FrozenSignal(triggerId, -1, actor, target, variables, contextTags, attachments, amount);
    }
}
