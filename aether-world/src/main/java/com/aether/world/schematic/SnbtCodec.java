package com.aether.world.schematic;

import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.regex.Pattern;

/**
 * Pure-Java SNBT serializer bridging parsed Sponge Schematic NBT objects to Paper's
 * {@code ItemFactory.createItemStack(String)} and {@code EntityFactory.createEntitySnapshot(String)}.
 */
public final class SnbtCodec {

    private static final Pattern SIMPLE_KEY = Pattern.compile("[A-Za-z0-9._+-]+");
    private static final Set<String> STRIPPED_ENTITY_KEYS = Set.of(
            "Pos", "UUID", "WorldUUIDLeast", "WorldUUIDMost", "Motion",
            "AetherEquipment", "AetherItemBytes", "AetherSnapshot"
    );

    private SnbtCodec() {
    }

    public static String toSnbt(@Nullable Object val) {
        if (val == null) {
            return "\"\"";
        }
        return switch (val) {
            case Boolean b -> b ? "1b" : "0b";
            case Byte b -> b + "b";
            case Short s -> s + "s";
            case Integer i -> String.valueOf(i);
            case Long l -> l + "L";
            case Float f -> f + "f";
            case Double d -> d + "d";
            case String s -> quoteString(s);
            case byte[] arr -> {
                StringJoiner j = new StringJoiner(",", "[B;", "]");
                for (byte b : arr) {
                    j.add(b + "b");
                }
                yield j.toString();
            }
            case int[] arr -> {
                StringJoiner j = new StringJoiner(",", "[I;", "]");
                for (int i : arr) {
                    j.add(String.valueOf(i));
                }
                yield j.toString();
            }
            case long[] arr -> {
                StringJoiner j = new StringJoiner(",", "[L;", "]");
                for (long l : arr) {
                    j.add(l + "L");
                }
                yield j.toString();
            }
            case List<?> list -> {
                StringJoiner j = new StringJoiner(",", "[", "]");
                for (Object elem : list) {
                    j.add(toSnbt(elem));
                }
                yield j.toString();
            }
            case Map<?, ?> map -> {
                StringJoiner j = new StringJoiner(",", "{", "}");
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null) {
                        continue;
                    }
                    String k = String.valueOf(entry.getKey());
                    String formattedKey = SIMPLE_KEY.matcher(k).matches() ? k : quoteString(k);
                    j.add(formattedKey + ":" + toSnbt(entry.getValue()));
                }
                yield j.toString();
            }
            default -> quoteString(String.valueOf(val));
        };
    }

    public static String toItemComponentSpec(String itemId, Map<?, ?> components) {
        String normalizedId = itemId.contains(":") ? itemId.trim() : "minecraft:" + itemId.trim();
        if (components == null || components.isEmpty()) {
            return normalizedId;
        }
        StringJoiner j = new StringJoiner(",", normalizedId + "[", "]");
        int added = 0;
        for (Map.Entry<?, ?> entry : components.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) {
                continue;
            }
            String k = String.valueOf(entry.getKey());
            if (k.startsWith("Aether")) {
                continue;
            }
            j.add(k + "=" + toSnbt(entry.getValue()));
            added++;
        }
        return added > 0 ? j.toString() : normalizedId;
    }

    public static String toEntitySnbt(String entityId, Map<String, Object> nbt) {
        Map<String, Object> cleaned = new LinkedHashMap<>();
        String normalizedId = entityId.contains(":") ? entityId.trim() : "minecraft:" + entityId.trim();
        cleaned.put("id", normalizedId);
        if (nbt != null) {
            for (Map.Entry<String, Object> entry : nbt.entrySet()) {
                String k = entry.getKey();
                if (k == null || entry.getValue() == null || STRIPPED_ENTITY_KEYS.contains(k) || "id".equals(k)) {
                    continue;
                }
                cleaned.put(k, entry.getValue());
            }
        }
        return toSnbt(cleaned);
    }

    private static String quoteString(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 2);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '"') {
                sb.append('\\');
            }
            sb.append(c);
        }
        sb.append('"');
        return sb.toString();
    }
}
