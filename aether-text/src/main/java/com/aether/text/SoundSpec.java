package com.aether.text;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import org.bukkit.Location;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Immutable, config-bindable sound specification supporting Adventure {@link Key},
 * {@link Sound.Source}, volume, pitch, and explicit silence ({@code "none"} / {@code "off"}).
 */
public record SoundSpec(
        @Nullable String key,
        Sound.Source source,
        float volume,
        float pitch
) {
    private static final Cache<SoundSpec, Sound> SOUND_CACHE = Caffeine.newBuilder().maximumSize(256).build();

    public static final SoundSpec NONE = new SoundSpec(null, Sound.Source.MASTER, 0.0f, 1.0f);

    public SoundSpec {
        key = (key == null || key.isBlank() || isSilentToken(key)) ? null : normalizeSoundKey(key);
        source = source != null ? source : Sound.Source.MASTER;
        volume = Float.isFinite(volume) ? Math.max(0.0f, volume) : 1.0f;
        pitch = Float.isFinite(pitch) ? Math.max(0.0f, Math.min(2.0f, pitch)) : 1.0f;
    }

    public static SoundSpec of(String key, float volume, float pitch) {
        return new SoundSpec(key, Sound.Source.MASTER, volume, pitch);
    }

    public static SoundSpec of(String key, Sound.Source source, float volume, float pitch) {
        return new SoundSpec(key, source, volume, pitch);
    }

    public boolean isSilent() {
        return key == null || volume <= 0.0f;
    }

    public @Nullable Sound toAdventureSound() {
        if (isSilent()) {
            return null;
        }
        Sound cached = SOUND_CACHE.getIfPresent(this);
        if (cached != null) {
            return cached;
        }
        try {
            Key k = key.indexOf(':') >= 0 ? Key.key(key) : Key.key("minecraft", key);
            Sound built = Sound.sound(k, source, volume, pitch);
            SOUND_CACHE.put(this, built);
            return built;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public void play(@Nullable Audience audience) {
        if (audience == null || isSilent()) {
            return;
        }
        Sound sound = toAdventureSound();
        if (sound != null) {
            audience.playSound(sound);
        }
    }

    public void playAt(@Nullable Audience audience, double x, double y, double z) {
        if (audience == null || isSilent()) {
            return;
        }
        Sound sound = toAdventureSound();
        if (sound != null) {
            audience.playSound(sound, x, y, z);
        }
    }

    public void playAt(@Nullable Audience audience, @Nullable Location loc) {
        if (audience == null || loc == null) {
            return;
        }
        playAt(audience, loc.getX(), loc.getY(), loc.getZ());
    }

    /**
     * Parses compact sound syntax:
     * <ul>
     *   <li>{@code none} / {@code off} / {@code silent} -> {@link #NONE}</li>
     *   <li>{@code key;volume;pitch;source} (semicolon-delimited; trailing fields optional)</li>
     *   <li>{@code key:volume:pitch} or {@code key:volume:pitch:source}</li>
     * </ul>
     */
    public static SoundSpec parse(@Nullable String raw) {
        return parse(raw, 1.0f, Sound.Source.MASTER);
    }

    public static SoundSpec parse(@Nullable String raw, float defaultVolume) {
        return parse(raw, defaultVolume, Sound.Source.MASTER);
    }

    public static SoundSpec parse(@Nullable String raw, float defaultVolume, @Nullable Sound.Source defaultSource) {
        if (raw == null || raw.isBlank()) {
            return NONE;
        }
        String trimmed = raw.trim();
        if (isSilentToken(trimmed)) {
            return NONE;
        }
        String keyStr;
        float volume = defaultVolume;
        float pitch = 1.0f;
        Sound.Source source = defaultSource != null ? defaultSource : Sound.Source.MASTER;

        if (trimmed.indexOf(';') >= 0) {
            String[] parts = trimmed.split(";");
            keyStr = parts[0].trim();
            boolean sourceFirst = false;
            if (parts.length >= 2) {
                Float parsed = tryFloat(parts[1]);
                if (parsed != null) {
                    volume = parsed;
                } else {
                    Sound.Source s = trySource(parts[1]);
                    if (s != null) {
                        source = s;
                        sourceFirst = true;
                    }
                }
            }
            if (parts.length >= 3) {
                Float parsed = tryFloat(parts[2]);
                if (parsed != null) {
                    if (sourceFirst) volume = parsed;
                    else pitch = parsed;
                } else {
                    Sound.Source s = trySource(parts[2]);
                    if (s != null) source = s;
                }
            }
            if (parts.length >= 4) {
                if (sourceFirst) {
                    Float parsed = tryFloat(parts[3]);
                    if (parsed != null) pitch = parsed;
                } else {
                    Sound.Source s = trySource(parts[3]);
                    if (s != null) source = s;
                }
            }
        } else {
            String[] parts = trimmed.split(":");
            int end = parts.length;
            if (end >= 2) {
                Sound.Source trailingSource = trySource(parts[end - 1]);
                if (trailingSource != null) {
                    source = trailingSource;
                    end--;
                }
            }
            if (end >= 3 && tryFloat(parts[end - 1]) != null && tryFloat(parts[end - 2]) != null) {
                pitch = Float.parseFloat(parts[end - 1].trim());
                volume = Float.parseFloat(parts[end - 2].trim());
                end -= 2;
            } else if (end >= 2 && tryFloat(parts[end - 1]) != null) {
                volume = Float.parseFloat(parts[end - 1].trim());
                end -= 1;
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < end; i++) {
                if (i > 0) sb.append(':');
                sb.append(parts[i]);
            }
            keyStr = sb.toString().trim();
        }
        if (keyStr.isEmpty() || isSilentToken(keyStr)) {
            return NONE;
        }
        return new SoundSpec(keyStr, source, volume, pitch);
    }

    public String toCompactString() {
        if (isSilent()) {
            return "none";
        }
        if (source == Sound.Source.MASTER) {
            return key + ";" + volume + ";" + pitch;
        }
        return key + ";" + volume + ";" + pitch + ";" + source.name();
    }

    private static boolean isSilentToken(String raw) {
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return s.equals("none") || s.equals("off") || s.equals("silent") || s.equals("disabled");
    }

    private static String normalizeSoundKey(String raw) {
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private static @Nullable Float tryFloat(String token) {
        String s = token.trim();
        if (s.isEmpty()) return null;
        char c0 = s.charAt(0);
        if ((c0 < '0' || c0 > '9') && c0 != '.' && c0 != '-' && c0 != '+') return null;
        try {
            float v = Float.parseFloat(s);
            return Float.isFinite(v) ? v : null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    public static @Nullable Sound.Source trySource(@Nullable String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String norm = token.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        switch (norm) {
            case "UI" -> { return Sound.Source.MASTER; }
            case "PLAYERS" -> { return Sound.Source.PLAYER; }
            case "RECORDS" -> { return Sound.Source.RECORD; }
            case "BLOCKS" -> { return Sound.Source.BLOCK; }
            case "HOSTILES" -> { return Sound.Source.HOSTILE; }
            case "NEUTRALS" -> { return Sound.Source.NEUTRAL; }
            case "VOICES" -> { return Sound.Source.VOICE; }
            default -> {}
        }
        try {
            return Sound.Source.valueOf(norm);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
