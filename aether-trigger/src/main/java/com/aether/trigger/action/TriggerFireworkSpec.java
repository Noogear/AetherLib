package com.aether.trigger.action;

import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.entity.Firework;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.meta.FireworkMeta;

import java.util.Locale;
import java.util.Map;

/**
 * Compiled firework specification parsed and spawned by trigger firework actions.
 */
public record TriggerFireworkSpec(Color color, int power, boolean flicker, boolean trail, FireworkEffect.Type type) {

    private static final Map<String, Color> NAMED_COLORS = Map.ofEntries(
            Map.entry("white", Color.WHITE),
            Map.entry("silver", Color.SILVER),
            Map.entry("light_gray", Color.SILVER),
            Map.entry("gray", Color.GRAY),
            Map.entry("grey", Color.GRAY),
            Map.entry("black", Color.BLACK),
            Map.entry("red", Color.RED),
            Map.entry("maroon", Color.MAROON),
            Map.entry("yellow", Color.YELLOW),
            Map.entry("olive", Color.OLIVE),
            Map.entry("lime", Color.LIME),
            Map.entry("green", Color.GREEN),
            Map.entry("aqua", Color.AQUA),
            Map.entry("cyan", Color.AQUA),
            Map.entry("teal", Color.TEAL),
            Map.entry("blue", Color.BLUE),
            Map.entry("navy", Color.NAVY),
            Map.entry("fuchsia", Color.FUCHSIA),
            Map.entry("magenta", Color.FUCHSIA),
            Map.entry("pink", Color.FUCHSIA),
            Map.entry("purple", Color.PURPLE),
            Map.entry("orange", Color.ORANGE),
            Map.entry("gold", Color.ORANGE)
    );

    public static TriggerFireworkSpec parse(String raw) {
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
                    if ("color".equals(k)) color = parseColor(v);
                    else if ("power".equals(k)) power = Integer.parseInt(v);
                    else if ("flicker".equals(k)) flicker = TriggerActionCaches.parseStrictBoolean(v);
                    else if ("trail".equals(k)) trail = TriggerActionCaches.parseStrictBoolean(v);
                    else if ("type".equals(k)) type = FireworkEffect.Type.valueOf(v.replace('-', '_').toUpperCase(Locale.ROOT));
                    else throw new IllegalArgumentException("Unknown firework option: " + k);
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

    public void spawn(LivingEntity target) {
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
        Color mapped = NAMED_COLORS.get(v.toLowerCase(Locale.ROOT));
        if (mapped == null) throw new IllegalArgumentException("Unknown firework color: " + raw);
        return mapped;
    }
}
