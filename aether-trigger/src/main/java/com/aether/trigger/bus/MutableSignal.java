package com.aether.trigger.bus;

import com.aether.action.EvalContext;
import com.aether.runtime.TypedKey;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.Biome;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Thread-local pooled mutable {@link TriggerSignal} that directly serves as {@link EvalContext}
 * during synchronous trigger dispatch. All references are cleared in {@link #reset()} inside a
 * {@code finally} block immediately after synchronous subscribers complete.
 */
public final class MutableSignal implements TriggerSignal {
    public static final int TRI_UNSET = 0;
    public static final int TRI_FALSE = 1;
    public static final int TRI_TRUE = 2;

    public static final int FLAG_PLAYER_PLACED = 0;
    public static final int FLAG_SPAWNER_MOB = 1;
    public static final int FLAG_SILK_TOUCH = 2;
    public static final int FLAG_IS_MATURE = 3;

    private final EventMutation mutation = new EventMutation();
    private boolean mutationActive;

    private String triggerId = "";
    private int triggerSlot = -1;
    private @Nullable Player actor;
    private @Nullable LivingEntity target;
    private double amount;
    private @Nullable Object rawEvent;
    private @Nullable FactExtractor<Object> extractor;
    private int slotIndex = -1;
    private @Nullable Plugin plugin;
    private @Nullable TriggerBus.ContextBridge bridge;
    private @Nullable Map<String, String> variables;
    private @Nullable Set<String> contextTags;
    private @Nullable Map<TypedKey<?>, Object> attachments;

    private int triStateBits;
    private @Nullable Biome cachedBiome;
    private boolean biomeCached;
    private @Nullable ItemStack cachedItem;
    private boolean itemCached;
    private @Nullable ItemStack cachedTool;
    private boolean toolCached;

    private @Nullable Map<String, String> materializedVars;
    private @Nullable Map<TypedKey<?>, Object> materializedAttachments;

    MutableSignal() {}

    @SuppressWarnings("unchecked")
    void bind(
            String triggerId,
            int triggerSlot,
            @Nullable Player actor,
            @Nullable LivingEntity target,
            double amount,
            @Nullable Object rawEvent,
            @Nullable FactExtractor<?> extractor,
            int slotIndex,
            @Nullable Plugin plugin,
            @Nullable TriggerBus.ContextBridge bridge,
            @Nullable Cancellable cancellable,
            @Nullable Map<String, String> variables,
            @Nullable Set<String> contextTags,
            @Nullable Map<TypedKey<?>, Object> attachments
    ) {
        this.triggerId = triggerId;
        this.triggerSlot = triggerSlot;
        this.actor = actor;
        this.target = target;
        this.amount = amount;
        this.rawEvent = rawEvent;
        this.extractor = (FactExtractor<Object>) extractor;
        this.slotIndex = slotIndex;
        this.plugin = plugin;
        this.bridge = bridge;
        this.variables = variables;
        this.contextTags = contextTags;
        this.attachments = attachments;
        this.triStateBits = 0;
        this.biomeCached = false;
        this.itemCached = false;
        this.toolCached = false;
        this.materializedVars = null;
        this.materializedAttachments = null;
        if (cancellable != null) {
            this.mutation.arm(cancellable);
            this.mutationActive = true;
        } else {
            this.mutationActive = false;
        }
    }

    void reset() {
        mutation.expire();
        mutationActive = false;
        triggerId = "";
        triggerSlot = -1;
        actor = null;
        target = null;
        amount = 0.0;
        rawEvent = null;
        extractor = null;
        slotIndex = -1;
        plugin = null;
        bridge = null;
        variables = null;
        contextTags = null;
        attachments = null;
        triStateBits = 0;
        cachedBiome = null;
        biomeCached = false;
        cachedItem = null;
        itemCached = false;
        cachedTool = null;
        toolCached = false;
        materializedVars = null;
        materializedAttachments = null;
    }

    public int slotIndex() {
        return slotIndex;
    }

    public int triState(int flagIndex) {
        return (triStateBits >>> (flagIndex << 1)) & 0x3;
    }

    public boolean cacheTriState(int flagIndex, boolean value) {
        int shift = flagIndex << 1;
        triStateBits = (triStateBits & ~(0x3 << shift)) | ((value ? TRI_TRUE : TRI_FALSE) << shift);
        return value;
    }

    public boolean hasCachedBiome() {
        return biomeCached;
    }

    public @Nullable Biome cachedBiome() {
        return cachedBiome;
    }

    public @Nullable Biome cacheBiome(@Nullable Biome biome) {
        this.cachedBiome = biome;
        this.biomeCached = true;
        return biome;
    }

    public boolean hasCachedItem() {
        return itemCached;
    }

    public @Nullable ItemStack cachedItem() {
        return cachedItem;
    }

    public @Nullable ItemStack cacheItem(@Nullable ItemStack item) {
        this.cachedItem = item;
        this.itemCached = true;
        return item;
    }

    public boolean hasCachedTool() {
        return toolCached;
    }

    public @Nullable ItemStack cachedTool() {
        return cachedTool;
    }

    public @Nullable ItemStack cacheTool(@Nullable ItemStack tool) {
        this.cachedTool = tool;
        this.toolCached = true;
        return tool;
    }

    @Override public String triggerId() { return triggerId; }
    @Override public int triggerSlot() { return triggerSlot; }
    @Override public @Nullable Player actor() { return actor; }
    @Override public @Nullable Player player() { return actor; }
    @Override public @Nullable LivingEntity target() { return target; }
    @Override public double amount() { return amount; }
    @Override public @Nullable Object rawEvent() { return rawEvent; }

    @Override
    public @Nullable Plugin plugin() {
        return plugin != null ? plugin : TriggerSignal.super.plugin();
    }

    @Override
    public Set<String> contextTags() {
        return contextTags != null ? contextTags : Set.of();
    }

    @Override
    public boolean hasContextTag(String tag) {
        if (tag == null || contextTags == null || contextTags.isEmpty()) return false;
        return contextTags.contains(tag.trim().toLowerCase(Locale.ROOT));
    }

    @Override
    public <T> @Nullable T attachment(TypedKey<T> key) {
        if (key == EventMutation.KEY) {
            return mutationActive ? key.type().cast(mutation) : null;
        }
        if (key == TARGET) {
            return target != null ? key.type().cast(target) : null;
        }
        if (attachments != null) {
            Object explicit = attachments.get(key);
            if (explicit != null && key.type().isInstance(explicit)) {
                return key.type().cast(explicit);
            }
        }
        if (extractor != null) {
            if (key == ITEM) {
                ItemStack stack = extractor.item(rawEvent, this);
                return stack != null ? key.type().cast(stack) : null;
            }
            if (key == BLOCK) {
                Object block = extractor.raw(rawEvent, this, "block");
                return block instanceof Material mat ? key.type().cast(mat) : null;
            }
            if (key == ENTITY) {
                Object entity = extractor.raw(rawEvent, this, "entity");
                return entity instanceof EntityType type ? key.type().cast(type) : null;
            }
        }
        return null;
    }

    @Override
    public @Nullable Object rawVariable(String key) {
        if (key.startsWith("target:")) {
            return resolveTargetRaw(plugin(), bridge, target, key.substring(7));
        }
        if (key.startsWith("var:")) {
            return bridge != null ? bridge.resolveStateRaw(actor, key.substring(4)) : null;
        }
        if (variables != null) {
            String local = variables.get(key);
            if (local != null) return local;
        }
        if (extractor != null) {
            Object extracted = extractor.raw(rawEvent, this, key);
            if (extracted != null) return extracted;
        }
        if (bridge != null && key.indexOf(':') > 0) {
            return bridge.resolveNamespaceRaw(this, key);
        }
        return null;
    }

    @Override
    public double numericVariable(String key) {
        if (key.startsWith("target:")) {
            return resolveTargetNumeric(plugin(), bridge, target, key.substring(7));
        }
        if (key.startsWith("var:")) {
            return bridge != null ? bridge.resolveStateNumber(actor, key.substring(4)) : Double.NaN;
        }
        if (extractor != null) {
            double extracted = extractor.numeric(rawEvent, this, key);
            if (!Double.isNaN(extracted)) return extracted;
        }
        return Double.NaN;
    }

    @Override
    public @Nullable Boolean boolVariable(String key) {
        if (key.startsWith("target:")) {
            return resolveTargetBool(plugin(), bridge, target, key.substring(7));
        }
        if (key.startsWith("var:")) {
            return bridge != null ? bridge.resolveStateFlag(actor, key.substring(4)) : null;
        }
        if (extractor != null) {
            return extractor.bool(rawEvent, this, key);
        }
        return null;
    }

    @Override
    public @Nullable String variable(String key) {
        if (key.startsWith("target:")) {
            return resolveTargetString(plugin(), bridge, target, key.substring(7));
        }
        if (key.startsWith("var:")) {
            return bridge != null ? bridge.resolveStateString(actor, key.substring(4)) : null;
        }
        if (variables != null) {
            String local = variables.get(key);
            if (local != null) return local;
        }
        if (extractor != null) {
            String extracted = extractor.string(rawEvent, this, key);
            if (extracted != null) return extracted;
        }
        if (bridge != null && key.indexOf(':') > 0) {
            return bridge.resolveNamespaceString(this, key);
        }
        return null;
    }

    @Override
    public Map<String, String> variables() {
        if (materializedVars != null) return materializedVars;
        Map<String, String> map = collectVariables(null);
        materializedVars = map.isEmpty() ? Map.of() : Collections.unmodifiableMap(map);
        return materializedVars;
    }

    @Override
    public Map<TypedKey<?>, Object> attachments() {
        if (materializedAttachments != null) return materializedAttachments;
        var map = new HashMap<TypedKey<?>, Object>(4);
        if (attachments != null) {
            map.putAll(attachments);
        }
        if (mutationActive) {
            map.put(EventMutation.KEY, mutation);
        }
        if (target != null) {
            map.put(TARGET, target);
        }
        if (extractor != null) {
            ItemStack item = extractor.item(rawEvent, this);
            if (item != null) map.putIfAbsent(ITEM, item);
            if (extractor.keys().contains("block") && extractor.raw(rawEvent, this, "block") instanceof Material mat) {
                map.putIfAbsent(BLOCK, mat);
            }
            if (extractor.keys().contains("entity") && extractor.raw(rawEvent, this, "entity") instanceof EntityType type) {
                map.putIfAbsent(ENTITY, type);
            }
        }
        materializedAttachments = map.isEmpty() ? Map.of() : Collections.unmodifiableMap(map);
        return materializedAttachments;
    }

    @Override
    public TriggerSignal snapshot() {
        return materialize(null, (byte) 0);
    }

    @Override
    public TriggerSignal snapshot(@Nullable Set<String> referencedKeys) {
        return materialize(referencedKeys, (byte) 0);
    }

    public FrozenSignal materialize(@Nullable Set<String> referencedKeys, byte depth) {
        Map<String, String> vars = collectVariables(referencedKeys);
        boolean includeAll = referencedKeys == null;
        boolean includeItem = includeAll || referencedKeys.contains("item");
        var atts = new HashMap<TypedKey<?>, Object>(4);
        if (attachments != null) {
            for (var entry : attachments.entrySet()) {
                TypedKey<?> key = entry.getKey();
                if (key == EventMutation.KEY) continue;
                if (key == ITEM) {
                    if (includeItem && entry.getValue() instanceof ItemStack stack) {
                        atts.put(ITEM, stack.clone());
                    }
                    continue;
                }
                atts.put(key, entry.getValue());
            }
        }
        if (target != null) {
            atts.put(TARGET, target);
        }
        if (extractor != null) {
            if (includeItem && !atts.containsKey(ITEM)) {
                ItemStack item = extractor.item(rawEvent, this);
                if (item != null) atts.put(ITEM, item.clone());
            }
            if ((includeAll || referencedKeys.contains("block")) && !atts.containsKey(BLOCK)
                    && extractor.keys().contains("block")
                    && extractor.raw(rawEvent, this, "block") instanceof Material mat) {
                atts.put(BLOCK, mat);
            }
            if ((includeAll || referencedKeys.contains("entity")) && !atts.containsKey(ENTITY)
                    && extractor.keys().contains("entity")
                    && extractor.raw(rawEvent, this, "entity") instanceof EntityType type) {
                atts.put(ENTITY, type);
            }
        }
        return new FrozenSignal(triggerId, triggerSlot, actor, target, vars,
                contextTags != null ? contextTags : Set.of(), atts, amount, plugin, bridge, depth);
    }

    private Map<String, String> collectVariables(@Nullable Set<String> referencedKeys) {
        Set<String> extractorKeys = extractor != null ? extractor.keys() : Set.of();
        if (referencedKeys != null) {
            if (referencedKeys.isEmpty()) return Map.of();
            var map = new HashMap<String, String>(referencedKeys.size());
            for (String key : referencedKeys) {
                if (variables != null) {
                    String explicit = variables.get(key);
                    if (explicit != null) {
                        map.put(key, explicit);
                        continue;
                    }
                }
                if (extractor != null && (extractorKeys.isEmpty() || extractorKeys.contains(key))) {
                    String extracted = extractor.string(rawEvent, this, key);
                    if (extracted != null) map.put(key, extracted);
                }
            }
            return map;
        }
        int capacity = (variables != null ? variables.size() : 0) + extractorKeys.size();
        if (capacity == 0) return Map.of();
        var map = new HashMap<String, String>(capacity);
        if (variables != null) {
            map.putAll(variables);
        }
        if (extractor != null) {
            for (String key : extractorKeys) {
                if (!map.containsKey(key)) {
                    String extracted = extractor.string(rawEvent, this, key);
                    if (extracted != null) map.put(key, extracted);
                }
            }
        }
        return map;
    }

    @Override
    public EvalContext context(@Nullable Plugin owner) {
        return this;
    }

    static @Nullable String resolveTargetString(@Nullable Plugin plugin, @Nullable TriggerBus.ContextBridge bridge,
                                                @Nullable LivingEntity target, String subject) {
        if (target == null) return null;
        if ("uuid".equals(subject)) return target.getUniqueId().toString();
        if ("player".equals(subject) && target instanceof Player player) return player.getName();
        if (bridge == null || (Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(target))) return null;
        return bridge.resolveTargetString(plugin, target, subject);
    }

    static @Nullable Object resolveTargetRaw(@Nullable Plugin plugin, @Nullable TriggerBus.ContextBridge bridge,
                                             @Nullable LivingEntity target, String subject) {
        if (target == null) return null;
        if ("uuid".equals(subject)) return target.getUniqueId().toString();
        if ("player".equals(subject) && target instanceof Player player) return player.getName();
        if (bridge == null || (Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(target))) return null;
        return bridge.resolveTargetRaw(plugin, target, subject);
    }

    static double resolveTargetNumeric(@Nullable Plugin plugin, @Nullable TriggerBus.ContextBridge bridge,
                                       @Nullable LivingEntity target, String subject) {
        if (target == null || bridge == null || (Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(target))) {
            return Double.NaN;
        }
        return bridge.resolveTargetNumeric(plugin, target, subject);
    }

    static @Nullable Boolean resolveTargetBool(@Nullable Plugin plugin, @Nullable TriggerBus.ContextBridge bridge,
                                               @Nullable LivingEntity target, String subject) {
        if (target == null || bridge == null || (Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(target))) {
            return null;
        }
        return bridge.resolveTargetBool(plugin, target, subject);
    }
}
