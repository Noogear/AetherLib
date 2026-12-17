package com.aether.world.schematic;
import com.aether.runtime.PaperMaterials;
import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Material;
import org.bukkit.block.Sign;
import org.bukkit.block.Skull;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.UUID;

/**
 * Skull profile and sign text NBT helpers extracted from {@link AetherWorldEngine}.
 */
public final class SchematicBlockEntityCodec {

    private SchematicBlockEntityCodec() {
    }

    @SuppressWarnings("UnstableApiUsage")
    public static void applySkullProfile(Skull skull, Map<String, Object> nbt) {
        if (nbt.get("AetherSkullProfile") instanceof Map<?, ?> aetherMap) {
            PlayerProfile profile = buildSkullProfile(
                    aetherMap.get("uuid") != null ? String.valueOf(aetherMap.get("uuid")) : null,
                    aetherMap.get("name") != null ? String.valueOf(aetherMap.get("name")) : null,
                    aetherMap.get("texture") != null ? String.valueOf(aetherMap.get("texture")) : null,
                    aetherMap.get("signature") != null ? String.valueOf(aetherMap.get("signature")) : null
            );
            if (profile != null) {
                skull.setProfile(ResolvableProfile.resolvableProfile(profile));
                skull.update(true, false);
                return;
            }
        }
        if (nbt.get("profile") instanceof Map<?, ?> profMap) {
            String name = profMap.get("name") != null ? String.valueOf(profMap.get("name")) : null;
            String texture = null;
            String signature = null;
            if (profMap.get("properties") instanceof List<?> props) {
                for (Object rawProp : props) {
                    if (rawProp instanceof Map<?, ?> prop && "textures".equals(String.valueOf(prop.get("name")))) {
                        texture = prop.get("value") != null ? String.valueOf(prop.get("value")) : null;
                        signature = prop.get("signature") != null ? String.valueOf(prop.get("signature")) : null;
                        break;
                    }
                }
            }
            PlayerProfile profile = buildSkullProfile(null, name, texture, signature);
            if (profile != null) {
                skull.setProfile(ResolvableProfile.resolvableProfile(profile));
                skull.update(true, false);
                return;
            }
        }
        Object ownerObj = nbt.get("SkullOwner");
        if (ownerObj instanceof String name && !name.isBlank()) {
            skull.setProfile(ResolvableProfile.resolvableProfile(Bukkit.createProfile(name)));
            skull.update(true, false);
        } else if (ownerObj instanceof Map<?, ?> ownerMap && ownerMap.get("Name") != null) {
            skull.setProfile(ResolvableProfile.resolvableProfile(Bukkit.createProfile(String.valueOf(ownerMap.get("Name")))));
            skull.update(true, false);
        }
    }

    private static @Nullable PlayerProfile buildSkullProfile(
            @Nullable String uuidStr,
            @Nullable String name,
            @Nullable String texture,
            @Nullable String signature
    ) {
        UUID uuid = null;
        if (uuidStr != null && !uuidStr.isBlank()) {
            try {
                uuid = UUID.fromString(uuidStr);
            } catch (IllegalArgumentException ignored) {
            }
        }
        String cleanName = (name != null && !name.isBlank()) ? name : null;
        if (uuid == null && cleanName == null && (texture == null || texture.isBlank())) {
            return null;
        }
        PlayerProfile profile = Bukkit.createProfile(
                uuid != null ? uuid : (texture != null ? UUID.nameUUIDFromBytes(texture.getBytes()) : UUID.randomUUID()),
                cleanName
        );
        if (texture != null && !texture.isBlank()) {
            if (signature != null && !signature.isBlank()) {
                profile.setProperty(new ProfileProperty("textures", texture, signature));
            } else {
                profile.setProperty(new ProfileProperty("textures", texture));
            }
        }
        return profile;
    }

    public static @Nullable ItemStack deserializeItemMap(Map<?, ?> itemMap) {
        if (itemMap.get("AetherItemBytes") instanceof String b64 && !b64.isBlank()) {
            try {
                byte[] raw = Base64.getDecoder().decode(b64);
                ItemStack restored = raw.length > 0 ? ItemStack.deserializeBytes(raw) : null;
                if (restored != null) {
                    return restored;
                }
            } catch (Throwable ignored) {
            }
        }
        Object rawId = itemMap.get("id");
        if (rawId == null) {
            return null;
        }
        String idStr = String.valueOf(rawId);
        int count = Math.max(1, asInt(itemMap.get("count"), asInt(itemMap.get("Count"), 1)));
        if (itemMap.get("components") instanceof Map<?, ?> components && !components.isEmpty()) {
            try {
                String spec = SnbtCodec.toItemComponentSpec(idStr, components);
                ItemStack created = Bukkit.getItemFactory().createItemStack(spec);
                created.setAmount(Math.min(created.getMaxStackSize(), count));
                return created;
            } catch (Throwable ignored) {
            }
        }
        Material mat = matchMaterial(idStr);
        if (mat == null || mat == Material.AIR) {
            return null;
        }
        return ItemStack.of(mat, Math.min(mat.getMaxStackSize(), count));
    }

    public static @Nullable Map<String, Object> serializeItemMap(int slot, ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("Slot", (byte) slot);
        m.put("id", stack.getType().getKey().asString());
        m.put("count", stack.getAmount());
        try {
            byte[] bytes = !stack.isEmpty() ? stack.serializeAsBytes() : null;
            if (bytes != null) {
                m.put("AetherItemBytes", Base64.getEncoder().encodeToString(bytes));
            }
        } catch (Throwable ignored) {
        }
        return m;
    }

    public static void applySignLines(
            Sign sign,
            Side side,
            @Nullable Object sideObj,
            @Nullable Map<String, Object> legacyRoot,
            Map<String, String> placeholders
    ) {
        if (sideObj instanceof Map<?, ?> sideMap) {
            SignSide signSide = sign.getSide(side);
            if (sideMap.get("messages") instanceof List<?> msgs) {
                for (int i = 0; i < Math.min(4, msgs.size()); i++) {
                    Component comp = parseJsonOrPlainComponent(String.valueOf(msgs.get(i)));
                    signSide.line(i, applySignPlaceholders(comp, placeholders));
                }
            }
            if (sideMap.get("has_glowing_text") instanceof Number n && n.intValue() != 0) {
                signSide.setGlowingText(true);
            }
            if (sideMap.get("color") instanceof String colorStr) {
                DyeColor dc = parseDyeColor(colorStr);
                if (dc != null) {
                    signSide.setColor(dc);
                }
            }
            return;
        }
        if (side == Side.FRONT && legacyRoot != null) {
            SignSide signSide = sign.getSide(Side.FRONT);
            for (int i = 0; i < 4; i++) {
                Object raw = legacyRoot.get("Text" + (i + 1));
                if (raw != null) {
                    Component comp = parseJsonOrPlainComponent(String.valueOf(raw));
                    signSide.line(i, applySignPlaceholders(comp, placeholders));
                }
            }
        }
    }

    private static Component applySignPlaceholders(Component comp, Map<String, String> placeholders) {
        if (placeholders == null || placeholders.isEmpty()) {
            return comp;
        }
        Component out = comp;
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            out = out.replaceText(b -> b.matchLiteral(entry.getKey()).replacement(entry.getValue()));
        }
        return out;
    }

    public static Component parseJsonOrPlainComponent(String raw) {
        if (raw == null || raw.isEmpty()) {
            return Component.empty();
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("{")) {
            try {
                return GsonComponentSerializer.gson().deserialize(trimmed);
            } catch (Throwable ignored) {
            }
        }
        return Component.text(extractPlainSignText(raw));
    }

    public static String extractPlainSignText(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length() >= 2) {
            trimmed = trimmed.substring(1, trimmed.length() - 1);
        }
        if (trimmed.startsWith("{") && trimmed.contains("\"text\"")) {
            int idx = trimmed.indexOf("\"text\"");
            int colon = trimmed.indexOf(':', idx);
            if (colon >= 0) {
                int q1 = trimmed.indexOf('"', colon + 1);
                int q2 = q1 >= 0 ? trimmed.indexOf('"', q1 + 1) : -1;
                if (q1 >= 0 && q2 > q1) {
                    return trimmed.substring(q1 + 1, q2);
                }
            }
        }
        return trimmed;
    }

    public static @Nullable String extractSpawnerEntityId(Map<String, Object> nbt) {
        if (nbt.get("SpawnData") instanceof Map<?, ?> spawnData) {
            if (spawnData.get("entity") instanceof Map<?, ?> entityMap && entityMap.get("id") != null) {
                return String.valueOf(entityMap.get("id"));
            }
            if (spawnData.get("id") != null) {
                return String.valueOf(spawnData.get("id"));
            }
        }
        return null;
    }

    public static @Nullable Material matchMaterial(String rawId) {
        String cleaned = rawId.trim();
        Material direct = PaperMaterials.find(cleaned);
        if (direct != null) {
            return direct;
        }
        if (cleaned.startsWith("minecraft:")) {
            return PaperMaterials.find(cleaned.substring("minecraft:".length()));
        }
        return null;
    }

    public static @Nullable DyeColor parseDyeColor(String raw) {
        try {
            return DyeColor.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    public static int asInt(@Nullable Object obj, int fallback) {
        return obj instanceof Number n ? n.intValue() : fallback;
    }

}
