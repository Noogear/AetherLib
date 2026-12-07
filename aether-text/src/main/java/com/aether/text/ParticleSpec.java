package com.aether.text;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Immutable, config-bindable particle effect specification supporting Paper 26.3+
 * particle resolution, count, XYZ offsets, speed, {@code longDistance} visibility, and typed
 * particle data ({@code dustColor}/{@code dustSize}, {@code blockMaterial}, {@code itemMaterial}).
 */
public record ParticleSpec(
        @Nullable String type,
        int count,
        double offsetX,
        double offsetY,
        double offsetZ,
        double speed,
        boolean longDistance,
        @Nullable Color dustColor,
        float dustSize,
        @Nullable Material blockMaterial,
        @Nullable Material itemMaterial
) {
    private static final Cache<String, Particle> PARTICLES = Caffeine.newBuilder().maximumSize(256).build();

    public static final ParticleSpec NONE = new ParticleSpec(
            null, 0, 0.0, 0.0, 0.0, 0.0, false, null, 1.0f, null, null
    );

    public ParticleSpec {
        type = (type == null || type.isBlank() || isNoneToken(type)) ? null : type.trim();
        count = Math.max(0, count);
        offsetX = Double.isFinite(offsetX) ? offsetX : 0.0;
        offsetY = Double.isFinite(offsetY) ? offsetY : 0.0;
        offsetZ = Double.isFinite(offsetZ) ? offsetZ : 0.0;
        speed = Double.isFinite(speed) ? speed : 0.0;
        dustSize = Float.isFinite(dustSize) && dustSize > 0.0f ? dustSize : 1.0f;
    }

    public static ParticleSpec simple(String type, int count, double offset, double speed) {
        return new ParticleSpec(type, count, offset, offset, offset, speed, false, null, 1.0f, null, null);
    }

    public static ParticleSpec dust(Color color, float size, int count, double offset) {
        return new ParticleSpec("DUST", count, offset, offset, offset, 0.0, false, color, size, null, null);
    }

    public boolean isDisabled() {
        return type == null || count <= 0;
    }

    public @Nullable Particle resolveBukkitParticle() {
        return resolveParticle(type);
    }

    public @Nullable Object buildData(@Nullable Particle particle) {
        if (particle == null) {
            return null;
        }
        Class<?> dataType = particle.getDataType();
        if (dataType == Void.class) {
            return null;
        }
        if (dataType == Particle.DustOptions.class) {
            Color c = dustColor != null ? dustColor : Color.WHITE;
            return new Particle.DustOptions(c, dustSize);
        }
        if (dataType == org.bukkit.block.data.BlockData.class && blockMaterial != null && blockMaterial.isBlock()) {
            return blockMaterial.createBlockData();
        }
        if (dataType == ItemStack.class && itemMaterial != null && itemMaterial.isItem()) {
            return ItemStack.of(itemMaterial);
        }
        if (dataType == Color.class) {
            return dustColor != null ? dustColor : Color.WHITE;
        }
        if (dataType == Float.class) {
            return dustSize;
        }
        return null;
    }

    public void spawn(@Nullable Location loc) {
        if (loc == null || isDisabled()) {
            return;
        }
        World world = loc.getWorld();
        if (world == null) {
            return;
        }
        Particle particle = resolveBukkitParticle();
        if (particle == null) {
            return;
        }
        Object data = buildData(particle);
        if (particle.getDataType() != Void.class && data == null) {
            return;
        }
        world.spawnParticle(particle, loc.getX(), loc.getY(), loc.getZ(), count, offsetX, offsetY, offsetZ, speed, data, longDistance);
    }

    public void spawn(Collection<Player> receivers, @Nullable Location location) {
        if (receivers.isEmpty() || location == null || location.getWorld() == null || isDisabled()) {
            return;
        }
        Particle particle = resolveBukkitParticle();
        if (particle == null) {
            return;
        }
        Object data = buildData(particle);
        if (data != null || particle.getDataType() == Void.class) {
            particle.builder().location(location).receivers(receivers).count(count).offset(offsetX, offsetY, offsetZ)
                    .speed(speed).data(data).force(longDistance).spawn();
        }
    }

    public void spawn(@Nullable Player player, @Nullable Location loc) {
        if (player == null || loc == null || isDisabled()) {
            return;
        }
        Particle particle = resolveBukkitParticle();
        if (particle == null) {
            return;
        }
        Object data = buildData(particle);
        if (particle.getDataType() != Void.class && data == null) {
            return;
        }
        player.spawnParticle(particle, loc.getX(), loc.getY(), loc.getZ(), count, offsetX, offsetY, offsetZ, speed, data);
    }

    /**
     * Parses compact particle syntax {@code TYPE;count;offset;speed} or {@code none}.
     */
    public static ParticleSpec parse(@Nullable String raw) {
        if (raw == null || raw.isBlank() || isNoneToken(raw)) {
            return NONE;
        }
        String[] parts = raw.trim().split(";");
        String type = parts[0].trim();
        int count = 6;
        double offset = 0.2;
        double speed = 0.02;
        if (parts.length >= 2) {
            try { count = Integer.parseInt(parts[1].trim()); } catch (NumberFormatException ignored) {}
        }
        if (parts.length >= 3) {
            try { offset = Double.parseDouble(parts[2].trim()); } catch (NumberFormatException ignored) {}
        }
        if (parts.length >= 4) {
            try { speed = Double.parseDouble(parts[3].trim()); } catch (NumberFormatException ignored) {}
        }
        return new ParticleSpec(type, count, offset, offset, offset, speed, false, null, 1.0f, null, null);
    }

    public static @Nullable Particle resolveParticle(@Nullable String raw) {
        if (raw == null || raw.isBlank() || isNoneToken(raw)) {
            return null;
        }
        String trimmed = raw.trim();
        Particle cached = PARTICLES.getIfPresent(trimmed);
        if (cached != null) {
            return cached;
        }
        Particle found = findParticle(trimmed);
        if (found != null) {
            PARTICLES.put(trimmed, found);
        }
        return found;
    }

    private static @Nullable Particle findParticle(String trimmed) {
        if (Bukkit.getServer() != null) {
            NamespacedKey ns = NamespacedKey.fromString(trimmed.toLowerCase(Locale.ROOT).replace('-', '_'));
            if (ns != null) {
                var reg = RegistryAccess.registryAccess().getRegistry(RegistryKey.PARTICLE_TYPE);
                Particle matched = reg.get(ns);
                if (matched != null) {
                    return matched;
                }
            }
            return null;
        }
        String upper = trimmed.toUpperCase(Locale.ROOT).replace('-', '_');
        if (upper.startsWith("MINECRAFT:")) {
            upper = upper.substring("MINECRAFT:".length());
        }
        try {
            return Particle.valueOf(upper);
        } catch (IllegalArgumentException _) {
            return null;
        }
    }

    private static boolean isNoneToken(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return s.equals("none") || s.equals("off") || s.equals("disabled");
    }
}
