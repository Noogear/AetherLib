package com.aether.trigger.action;

import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.entity.Firework;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.meta.FireworkMeta;

import java.util.Locale;

/**
 * Compiled firework specification parsed and spawned by {@link TriggerActionLibrary}.
 */
record TriggerFireworkSpec(Color color, int power, boolean flicker, boolean trail, FireworkEffect.Type type) {

    static TriggerFireworkSpec parse(String raw) {
        Color color = Color.YELLOW;
        int power = 1;
        boolean flicker = false;
        boolean trail = false;
        FireworkEffect.Type type = FireworkEffect.Type.BALL;
        String trimmed = raw.trim();
        if (!trimmed.isEmpty()) {
            int positional = 0;
            for (String token : trimmed.split("\\s+")) {
                int eq = token.indexOf('=');
                if (eq > 0) {
                    String k = token.substring(0, eq).toLowerCase(Locale.ROOT);
                    String v = token.substring(eq + 1);
                    switch (k) {
                        case "color" -> color = parseColor(v);
                        case "power" -> power = Integer.parseInt(v);
                        case "flicker" -> flicker = TriggerActionLibrary.parseStrictBoolean(v);
                        case "trail" -> trail = TriggerActionLibrary.parseStrictBoolean(v);
                        case "type" -> type = FireworkEffect.Type.valueOf(v.replace('-', '_').toUpperCase(Locale.ROOT));
                        default -> throw new IllegalArgumentException("Unknown firework option: " + k);
                    }
                } else {
                    if (positional == 0) color = parseColor(token);
                    else if (positional == 1) power = Integer.parseInt(token);
                    else throw new IllegalArgumentException("Unexpected firework token: " + token);
                    positional++;
                }
            }
        }
        if (power < 0 || power > 4) throw new IllegalArgumentException("Firework power must be 0..4");
        return new TriggerFireworkSpec(color, power, flicker, trail, type);
    }

    void spawn(LivingEntity target) {
        Firework firework = target.getWorld().spawn(target.getLocation(), Firework.class, entity -> {
            FireworkMeta meta = entity.getFireworkMeta();
            meta.setPower(power);
            meta.addEffect(FireworkEffect.builder()
                    .with(type)
                    .withColor(color)
                    .flicker(flicker)
                    .trail(trail)
                    .build());
            entity.setFireworkMeta(meta);
        });
        if (power == 0) {
            firework.detonate();
        }
    }

    private static Color parseColor(String raw) {
        String v = raw.trim();
        if (v.startsWith("#") && v.length() == 7) {
            return Color.fromRGB(Integer.parseInt(v.substring(1), 16));
        }
        return switch (v.toLowerCase(Locale.ROOT)) {
            case "white" -> Color.WHITE;
            case "silver", "light_gray" -> Color.SILVER;
            case "gray", "grey" -> Color.GRAY;
            case "black" -> Color.BLACK;
            case "red" -> Color.RED;
            case "maroon" -> Color.MAROON;
            case "yellow" -> Color.YELLOW;
            case "olive" -> Color.OLIVE;
            case "lime" -> Color.LIME;
            case "green" -> Color.GREEN;
            case "aqua", "cyan" -> Color.AQUA;
            case "teal" -> Color.TEAL;
            case "blue" -> Color.BLUE;
            case "navy" -> Color.NAVY;
            case "fuchsia", "magenta", "pink" -> Color.FUCHSIA;
            case "purple" -> Color.PURPLE;
            case "orange", "gold" -> Color.ORANGE;
            default -> throw new IllegalArgumentException("Unknown firework color: " + raw);
        };
    }
}
