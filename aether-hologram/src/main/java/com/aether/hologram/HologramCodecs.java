package com.aether.hologram;

import com.aether.config.codec.CodecRegistry;
import com.aether.config.codec.ConfigCodec;
import com.aether.config.node.ConfigNode;
import com.aether.config.paper.PaperCodecs;
import com.aether.config.view.ConfigSection;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Bidirectional {@link ConfigCodec} for {@link HologramDisplayOptions}.
 */
public final class HologramCodecs {

    private HologramCodecs() {
    }

    public static final ConfigCodec<HologramDisplayOptions> DISPLAY_OPTIONS = ConfigCodec.of(
            val -> {
                if (val.isNull()) {
                    return HologramDisplayOptions.DEFAULT;
                }
                return parse(val.asSection());
            },
            (opts, ctx) -> encode(opts != null ? opts : HologramDisplayOptions.DEFAULT)
    );

    public static CodecRegistry registerDefaults(CodecRegistry registry) {
        return registry.register(HologramDisplayOptions.class, DISPLAY_OPTIONS);
    }

    public static HologramDisplayOptions parse(ConfigSection sec) {
        HologramDisplayOptions d = HologramDisplayOptions.DEFAULT;
        byte billboard = parseBillboard(sec.getString("billboard", null), d.billboard());
        float uniformScale = (float) sec.getDouble("scale", d.scaleX());
        float sx = sec.has("scale-x") ? (float) sec.getDouble("scale-x", uniformScale) : uniformScale;
        float sy = sec.has("scale-y") ? (float) sec.getDouble("scale-y", uniformScale) : uniformScale;
        float sz = sec.has("scale-z") ? (float) sec.getDouble("scale-z", uniformScale) : uniformScale;
        int lineWidth = Math.max(1, sec.getInt("line-width", d.lineWidth()));
        int bgColor = sec.has("background-color")
                ? PaperCodecs.parseArgbColor(sec, "background-color", d.backgroundColor())
                : d.backgroundColor();
        byte opacity = (byte) sec.getInt("text-opacity", d.textOpacity());
        boolean shadow = sec.getBoolean("shadow", d.shadow());
        boolean seeThrough = sec.getBoolean("see-through", d.seeThrough());
        boolean defaultBg = sec.getBoolean("default-background", d.defaultBackground());
        byte alignment = parseAlignment(sec.getString("alignment", null), d.alignment());
        float viewRange = (float) Math.max(0.01, sec.getDouble("view-range", d.viewRange()));
        int brightness = parseBrightness(sec, d.brightness());
        int interp = Math.max(0, sec.getInt("interpolation-duration", d.interpolationDuration()));
        int tp = Math.max(0, sec.getInt("teleport-duration", d.teleportDuration()));
        float yaw = (float) sec.getDouble("yaw", d.yaw());
        float pitch = (float) sec.getDouble("pitch", d.pitch());
        return new HologramDisplayOptions(
                billboard, sx, sy, sz, lineWidth, bgColor, opacity,
                shadow, seeThrough, defaultBg, alignment, viewRange,
                brightness, interp, tp, yaw, pitch
        );
    }

    public static ConfigNode encode(HologramDisplayOptions opts) {
        List<ConfigNode.MapEntry> entries = new ArrayList<>();
        entries.add(ConfigNode.MapEntry.of("billboard", ConfigNode.ScalarNode.of(billboardName(opts.billboard()))));
        if (opts.scaleX() == opts.scaleY() && opts.scaleY() == opts.scaleZ()) {
            entries.add(ConfigNode.MapEntry.of("scale", ConfigNode.ScalarNode.of(opts.scaleX())));
        } else {
            entries.add(ConfigNode.MapEntry.of("scale-x", ConfigNode.ScalarNode.of(opts.scaleX())));
            entries.add(ConfigNode.MapEntry.of("scale-y", ConfigNode.ScalarNode.of(opts.scaleY())));
            entries.add(ConfigNode.MapEntry.of("scale-z", ConfigNode.ScalarNode.of(opts.scaleZ())));
        }
        entries.add(ConfigNode.MapEntry.of("line-width", ConfigNode.ScalarNode.of(opts.lineWidth())));
        entries.add(ConfigNode.MapEntry.of("background-color", ConfigNode.ScalarNode.of(String.format("#%08X", opts.backgroundColor()))));
        entries.add(ConfigNode.MapEntry.of("text-opacity", ConfigNode.ScalarNode.of((int) opts.textOpacity())));
        entries.add(ConfigNode.MapEntry.of("shadow", ConfigNode.ScalarNode.of(opts.shadow())));
        entries.add(ConfigNode.MapEntry.of("see-through", ConfigNode.ScalarNode.of(opts.seeThrough())));
        entries.add(ConfigNode.MapEntry.of("default-background", ConfigNode.ScalarNode.of(opts.defaultBackground())));
        entries.add(ConfigNode.MapEntry.of("alignment", ConfigNode.ScalarNode.of(alignmentName(opts.alignment()))));
        entries.add(ConfigNode.MapEntry.of("view-range", ConfigNode.ScalarNode.of(opts.viewRange())));
        entries.add(ConfigNode.MapEntry.of("brightness", ConfigNode.ScalarNode.of(opts.brightness())));
        entries.add(ConfigNode.MapEntry.of("interpolation-duration", ConfigNode.ScalarNode.of(opts.interpolationDuration())));
        entries.add(ConfigNode.MapEntry.of("teleport-duration", ConfigNode.ScalarNode.of(opts.teleportDuration())));
        if (opts.yaw() != 0.0f) entries.add(ConfigNode.MapEntry.of("yaw", ConfigNode.ScalarNode.of(opts.yaw())));
        if (opts.pitch() != 0.0f) entries.add(ConfigNode.MapEntry.of("pitch", ConfigNode.ScalarNode.of(opts.pitch())));
        return ConfigNode.MapNode.ofEntries(entries);
    }

    private static int parseBrightness(ConfigSection sec, int fallback) {
        if (sec.has("block-light") || sec.has("sky-light")) {
            int block = Math.max(0, Math.min(15, sec.getInt("block-light", 15)));
            int sky = Math.max(0, Math.min(15, sec.getInt("sky-light", 15)));
            return (block << 4) | (sky << 20);
        }
        if (sec.has("brightness")) {
            String raw = sec.getString("brightness", "");
            if ("full".equalsIgnoreCase(raw) || "max".equalsIgnoreCase(raw)) {
                return HologramDisplayOptions.FULL_BRIGHT;
            }
            if ("auto".equalsIgnoreCase(raw) || "none".equalsIgnoreCase(raw)) {
                return -1;
            }
            return sec.getInt("brightness", fallback);
        }
        return fallback;
    }

    private static byte parseBillboard(String raw, byte fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "FIXED", "0" -> (byte) 0;
            case "VERTICAL", "1" -> (byte) 1;
            case "HORIZONTAL", "2" -> (byte) 2;
            case "CENTER", "3" -> (byte) 3;
            default -> fallback;
        };
    }

    private static String billboardName(byte b) {
        return switch (b) {
            case 0 -> "FIXED";
            case 1 -> "VERTICAL";
            case 2 -> "HORIZONTAL";
            default -> "CENTER";
        };
    }

    private static byte parseAlignment(String raw, byte fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "CENTER", "0" -> (byte) 0;
            case "LEFT", "1" -> (byte) 1;
            case "RIGHT", "2" -> (byte) 2;
            default -> fallback;
        };
    }

    private static String alignmentName(byte a) {
        return switch (a) {
            case 1 -> "LEFT";
            case 2 -> "RIGHT";
            default -> "CENTER";
        };
    }
}
