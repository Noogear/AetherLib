package com.aether.dialog.canvas;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;

public final class SpaceFont {
    public static final Key FONT = Key.key("aether_dialog:space");
    private static final char START = '\uE100';
    private static final int POWERS = 11;
    private static final int MAX = (1 << POWERS) - 1;

    public static Key font(String namespace) { return Key.key(namespace, "space"); }
    public static String assetPath(String namespace) { return "assets/" + namespace + "/font/space.json"; }

    private final Key font;
    private final java.util.concurrent.atomic.AtomicReferenceArray<Component> moves =
            new java.util.concurrent.atomic.AtomicReferenceArray<>(2 * MAX + 1);

    public SpaceFont(Key font) { this.font = font; }

    public Component move(int distance) {
        if (distance == 0) return Component.empty();
        if (distance < -MAX || distance > MAX) throw new IllegalArgumentException("Canvas offset exceeds " + MAX);
        int index = distance + MAX;
        var cached = moves.get(index);
        if (cached != null) return cached;
        int sign = distance < 0 ? POWERS : 0;
        int remaining = Math.abs(distance);
        StringBuilder text = new StringBuilder(Integer.bitCount(remaining));
        while (remaining != 0) {
            int bit = Integer.numberOfTrailingZeros(remaining);
            text.append((char) (START + sign + bit));
            remaining &= remaining - 1;
        }
        var component = Component.text(text.toString()).font(font).decoration(TextDecoration.BOLD, false);
        return moves.compareAndExchange(index, null, component) instanceof Component existing ? existing : component;
    }

    public static byte[] asset() {
        Map<Character, Integer> values = new LinkedHashMap<>();
        for (int i = 0; i < POWERS; i++) {
            values.put((char) (START + i), 1 << i);
            values.put((char) (START + POWERS + i), -(1 << i));
        }
        var json = new StringBuilder("{\"providers\":[{\"type\":\"space\",\"advances\":{");
        for (var entry : values.entrySet()) json.append('"').append(entry.getKey()).append("\":").append(entry.getValue()).append(',');
        return json.deleteCharAt(json.length() - 1).append("}}]}").toString().getBytes(StandardCharsets.UTF_8);
    }
}
