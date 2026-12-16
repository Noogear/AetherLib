package com.aether.runtime.stat;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Generation-fenced MC 26.3+ native {@link AttributeModifier} delta synchronizer.
 * Isolates each plugin under its own {@code modifierNamespace} for deterministic, leak-free cleanup.
 */
public final class AttributeSyncService implements AutoCloseable {

    private static final Pattern INVALID_KEY_CHARS = Pattern.compile("[^a-z0-9._/-]");
    private static final int MAX_KEY_CACHE_SIZE = 2048;

    @FunctionalInterface
    public interface AttributeCollector {
        void add(String modifierKey, String attributeId, AttributeModifier.Operation operation, double amount);
    }

    private record DesiredModifier(Attribute attribute, double amount, AttributeModifier.Operation operation) {}

    private final String modifierNamespace;
    private final ConcurrentHashMap<String, Attribute> attrCache = new ConcurrentHashMap<>(48);
    private final ConcurrentHashMap<String, NamespacedKey> keyCache = new ConcurrentHashMap<>(64);
    private final ConcurrentHashMap<UUID, AtomicLong> generations = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Map<NamespacedKey, Attribute>> applied = new ConcurrentHashMap<>();

    public AttributeSyncService(String modifierNamespace) {
        Objects.requireNonNull(modifierNamespace, "modifierNamespace");
        String norm = modifierNamespace.trim().toLowerCase(Locale.ROOT);
        if (norm.isEmpty()) {
            throw new IllegalArgumentException("modifierNamespace must not be blank");
        }
        this.modifierNamespace = norm;
    }

    public String modifierNamespace() {
        return modifierNamespace;
    }

    public long nextGeneration(UUID playerId) {
        return generations.computeIfAbsent(playerId, _ -> new AtomicLong(0L)).incrementAndGet();
    }

    /**
     * Synchronizes a player's native attributes strictly on their Folia entity thread.
     * Rejects stale out-of-order sync requests whose {@code generation} has been superseded
     * before invoking {@code emitter}.
     */
    public void sync(Player player, long generation, Consumer<AttributeCollector> emitter) {
        AtomicLong gen = generations.computeIfAbsent(player.getUniqueId(), _ -> new AtomicLong(0L));
        if (generation < gen.get()) {
            return;
        }
        gen.set(generation);

        Map<NamespacedKey, DesiredModifier> desired = new LinkedHashMap<>();
        emitter.accept((modifierKey, attributeId, operation, amount) -> {
            if (Math.abs(amount) < 1e-9) return;
            Attribute attr = resolveAttribute(attributeId);
            if (attr == null) return;
            desired.put(keyFor(modifierKey), new DesiredModifier(attr, amount, operation));
        });

        Map<NamespacedKey, Attribute> prev = applied.computeIfAbsent(player.getUniqueId(), _ -> new LinkedHashMap<>());

        // Remove stale modifiers
        if (!prev.isEmpty()) {
            Set<NamespacedKey> toRemove = null;
            for (NamespacedKey existingKey : prev.keySet()) {
                if (!desired.containsKey(existingKey)) {
                    if (toRemove == null) toRemove = new LinkedHashSet<>();
                    toRemove.add(existingKey);
                }
            }
            if (toRemove != null) {
                for (NamespacedKey staleKey : toRemove) {
                    Attribute attr = prev.remove(staleKey);
                    if (attr != null) {
                        AttributeInstance inst = player.getAttribute(attr);
                        if (inst != null) inst.removeModifier(staleKey);
                    }
                }
            }
        }

        // Apply/update delta modifiers
        for (var entry : desired.entrySet()) {
            NamespacedKey key = entry.getKey();
            DesiredModifier target = entry.getValue();
            Attribute oldAttr = prev.get(key);
            if (oldAttr != null && !oldAttr.equals(target.attribute())) {
                AttributeInstance oldInst = player.getAttribute(oldAttr);
                if (oldInst != null) oldInst.removeModifier(key);
            }
            AttributeInstance inst = player.getAttribute(target.attribute());
            if (inst == null) {
                prev.remove(key);
                continue;
            }
            AttributeModifier current = inst.getModifier(key);
            if (current != null
                    && current.getOperation() == target.operation()
                    && Math.abs(current.getAmount() - target.amount()) < 1e-9) {
                prev.put(key, target.attribute());
                continue;
            }
            if (current != null) {
                inst.removeModifier(key);
            }
            inst.addTransientModifier(new AttributeModifier(key, target.amount(), target.operation()));
            prev.put(key, target.attribute());
        }
    }

    /** Strips all transient/lingering modifiers in this service's namespace from a player. */
    public void clearPlayer(Player player) {
        UUID pid = player.getUniqueId();
        nextGeneration(pid);
        Map<NamespacedKey, Attribute> prev = applied.remove(pid);
        if (prev != null) {
            for (var e : prev.entrySet()) {
                AttributeInstance inst = player.getAttribute(e.getValue());
                if (inst != null) inst.removeModifier(e.getKey());
            }
        }
        // Defensive sweep over attribute registry so nothing survives crashes/reloads
        Registry<Attribute> reg = RegistryAccess.registryAccess().getRegistry(RegistryKey.ATTRIBUTE);
        for (Attribute attr : reg) {
            AttributeInstance inst = player.getAttribute(attr);
            if (inst == null) continue;
            for (AttributeModifier mod : inst.getModifiers()) {
                if (modifierNamespace.equals(mod.getKey().getNamespace())) {
                    inst.removeModifier(mod.getKey());
                }
            }
        }
        generations.remove(pid);
    }

    public @Nullable Attribute resolveAttribute(@Nullable String raw) {
        if (raw == null || raw.isBlank()) return null;
        Attribute cached = attrCache.get(raw);
        if (cached != null) return cached;
        String norm = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        if (norm.startsWith("generic.")) norm = norm.substring("generic.".length());
        if (norm.startsWith("player.")) norm = norm.substring("player.".length());
        NamespacedKey key = norm.contains(":") ? NamespacedKey.fromString(norm) : NamespacedKey.minecraft(norm);
        if (key == null) return null;
        Attribute resolved = RegistryAccess.registryAccess().getRegistry(RegistryKey.ATTRIBUTE).get(key);
        if (resolved != null) attrCache.putIfAbsent(raw, resolved);
        return resolved;
    }

    public void clearAttributeCache() {
        attrCache.clear();
        keyCache.clear();
    }

    @Override
    public void close() {
        applied.clear();
        generations.clear();
        attrCache.clear();
        keyCache.clear();
    }

    private NamespacedKey keyFor(String rawKey) {
        NamespacedKey cached = keyCache.get(rawKey);
        if (cached != null) return cached;
        NamespacedKey created = new NamespacedKey(modifierNamespace, sanitizeKey(rawKey));
        if (keyCache.size() >= MAX_KEY_CACHE_SIZE) {
            keyCache.clear();
        }
        keyCache.putIfAbsent(rawKey, created);
        return created;
    }

    private static String sanitizeKey(String raw) {
        return INVALID_KEY_CHARS.matcher(raw.toLowerCase(Locale.ROOT)).replaceAll("_");
    }
}
