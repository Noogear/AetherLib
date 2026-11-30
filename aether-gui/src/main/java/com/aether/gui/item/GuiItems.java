package com.aether.gui.item;

import com.aether.config.paper.MessageBundle;
import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Adventure-friendly {@link ItemStack} builder utilities for YAML-driven Paper 1.21.4+ GUIs,
 * with parsed {@link Sound} caching to avoid per-click string parsing.
 */
public final class GuiItems {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final ConcurrentHashMap<String, Sound> SOUND_CACHE = new ConcurrentHashMap<>();

    private GuiItems() {
    }

    public static Component mm(String miniMessage, TagResolver... resolvers) {
        if (miniMessage == null || miniMessage.isEmpty()) {
            return Component.empty();
        }
        String normalized = MessageBundle.normalizePlaceholders(miniMessage);
        Component parsed = (resolvers == null || resolvers.length == 0)
                ? MM.deserialize(normalized)
                : MM.deserialize(normalized, TagResolver.resolver(resolvers));
        return parsed.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    public static Component plain(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    public static ItemStack filler(Material material) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(" "));
            meta.setHideTooltip(true);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    public static ItemStack button(Material material, Component name, Component... lore) {
        return button(material, name, List.of(lore), false);
    }

    public static ItemStack button(Material material, Component name, List<Component> lore, boolean glowing) {
        return fromSpec(null, material, name, lore, glowing, null);
    }

    public static ItemStack playerHead(UUID playerId, Component name, List<Component> lore) {
        return fromSpec(null, Material.PLAYER_HEAD, name, lore, false, playerId != null ? Bukkit.getOfflinePlayer(playerId) : null);
    }

    public static ItemStack iconButton(
            @Nullable String iconSpec,
            Material fallback,
            Component name,
            List<Component> lore,
            boolean glowing
    ) {
        String spec = iconSpec != null ? iconSpec.trim() : "";
        if (spec.isEmpty()) {
            return button(fallback, name, lore, glowing);
        }
        if (spec.startsWith("head:") || spec.startsWith("base64:") || spec.startsWith("player:")) {
            GuiItemSpec itemSpec = new GuiItemSpec(
                    "PLAYER_HEAD", 1, null, List.of(), glowing, false, null, null, spec, null, List.of(), null
            );
            return fromSpec(itemSpec, Material.PLAYER_HEAD, name, lore, glowing, null);
        }
        GuiItemSpec itemSpec = new GuiItemSpec(
                spec, 1, null, List.of(), glowing, false, null, null, null, null, List.of(), null
        );
        return fromSpec(itemSpec, fallback, name, lore, glowing, null);
    }

    public static ItemStack fromSpec(
            @Nullable GuiItemSpec spec,
            Material fallbackMaterial,
            @Nullable Component fallbackName,
            List<Component> fallbackLore,
            boolean fallbackGlow,
            @Nullable OfflinePlayer skullOwner,
            TagResolver... resolvers
    ) {
        Material mat = resolveMaterial(spec != null ? spec.material() : null, fallbackMaterial, resolvers);
        int amount = spec != null ? spec.amount() : 1;
        ItemStack stack = new ItemStack(mat, amount);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }

        if (spec != null && spec.name() != null) {
            meta.displayName(mm(spec.name(), resolvers));
        } else if (fallbackName != null) {
            meta.displayName(fallbackName);
        }

        if (spec != null && !spec.lore().isEmpty()) {
            List<Component> lore = new ArrayList<>(spec.lore().size());
            for (String line : spec.lore()) {
                lore.add(mm(line, resolvers));
            }
            meta.lore(lore);
        } else if (fallbackLore != null && !fallbackLore.isEmpty()) {
            meta.lore(fallbackLore);
        }

        boolean glow = (spec != null && spec.glow()) || fallbackGlow;
        if (glow) {
            meta.setEnchantmentGlintOverride(true);
        }
        if (spec != null && spec.hideTooltip()) {
            meta.setHideTooltip(true);
        }
        if (spec != null && spec.itemModel() != null && !spec.itemModel().isBlank()) {
            NamespacedKey key = NamespacedKey.fromString(spec.itemModel().trim().toLowerCase(Locale.ROOT));
            if (key != null) {
                meta.setItemModel(key);
            }
        }
        if (spec != null && spec.customModelData() != null) {
            CustomModelDataComponent cmd = meta.getCustomModelDataComponent();
            cmd.setFloats(List.of(spec.customModelData().floatValue()));
            meta.setCustomModelDataComponent(cmd);
        }
        if (spec != null && spec.color() != null && !spec.color().isBlank()) {
            Color parsed = parseHexColor(spec.color());
            if (parsed != null) {
                if (meta instanceof LeatherArmorMeta leather) {
                    leather.setColor(parsed);
                } else if (meta instanceof PotionMeta potion) {
                    potion.setColor(parsed);
                } else if (meta instanceof MapMeta mapMeta) {
                    mapMeta.setColor(parsed);
                }
            }
        }
        if (meta instanceof SkullMeta skull) {
            applySkull(skull, spec != null ? spec.head() : null, skullOwner);
        }
        if (spec != null && !spec.itemFlags().isEmpty()) {
            for (String flagName : spec.itemFlags()) {
                try {
                    meta.addItemFlags(ItemFlag.valueOf(flagName.trim().toUpperCase(Locale.ROOT)));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }

        stack.setItemMeta(meta);
        return stack;
    }

    public static void playClickSound(@Nullable Player player, @Nullable GuiItemSpec spec) {
        if (player == null || spec == null) {
            return;
        }
        playClickSound(player, spec.clickSound());
    }

    public static void playClickSound(@Nullable Player player, @Nullable String soundKey) {
        if (player == null || soundKey == null || soundKey.isBlank()) {
            return;
        }
        Sound sound = SOUND_CACHE.computeIfAbsent(soundKey.trim(), GuiItems::parseSound);
        if (sound != null) {
            player.playSound(sound);
        }
    }

    public static @Nullable Sound parseSound(String trimmed) {
        try {
            String[] parts = trimmed.split(":");
            String keyStr;
            float volume = 0.8f;
            float pitch = 1.0f;
            if (parts.length >= 2 && isFloat(parts[parts.length - 1])) {
                if (parts.length >= 3 && isFloat(parts[parts.length - 2])) {
                    pitch = Float.parseFloat(parts[parts.length - 1]);
                    volume = Float.parseFloat(parts[parts.length - 2]);
                    keyStr = joinUntil(parts, parts.length - 2);
                } else {
                    volume = Float.parseFloat(parts[parts.length - 1]);
                    keyStr = joinUntil(parts, parts.length - 1);
                }
            } else {
                keyStr = trimmed;
            }
            String normalized = keyStr.toLowerCase(Locale.ROOT).replace('_', '.');
            Key key = normalized.contains(":") ? Key.key(normalized) : Key.key("minecraft", normalized);
            return Sound.sound(key, Sound.Source.MASTER, volume, pitch);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Material resolveMaterial(@Nullable String name, Material fallback, TagResolver... resolvers) {
        if (name == null || name.isBlank()) {
            return fallback;
        }
        String candidate = name.trim();
        if (candidate.toLowerCase(Locale.ROOT).startsWith("head:")) {
            return Material.PLAYER_HEAD;
        }
        if ((candidate.indexOf('{') >= 0 || candidate.indexOf('<') >= 0) && resolvers != null && resolvers.length > 0) {
            String resolved = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                    .serialize(mm(candidate, resolvers)).trim();
            if (resolved.isEmpty() || resolved.indexOf('{') >= 0 || resolved.indexOf('<') >= 0) {
                return fallback;
            }
            candidate = resolved;
        } else if (candidate.indexOf('{') >= 0 || candidate.indexOf('<') >= 0) {
            return fallback;
        }
        Material matched = Material.matchMaterial(candidate.toUpperCase(Locale.ROOT));
        return matched != null ? matched : fallback;
    }

    private static void applySkull(SkullMeta skull, @Nullable String headSpec, @Nullable OfflinePlayer fallbackOwner) {
        if (headSpec != null && !headSpec.isBlank()) {
            String trimmed = headSpec.trim();
            if (trimmed.startsWith("base64:")) {
                applyBase64Texture(skull, trimmed.substring("base64:".length()).trim());
                return;
            }
            if (trimmed.startsWith("player:")) {
                String playerName = trimmed.substring("player:".length()).trim();
                if (!playerName.isEmpty() && Bukkit.getServer() != null) {
                    skull.setPlayerProfile(Bukkit.createProfile(playerName));
                    return;
                }
            }
            if (trimmed.length() > 32) {
                applyBase64Texture(skull, trimmed);
                return;
            }
        }
        if (fallbackOwner != null) {
            skull.setOwningPlayer(fallbackOwner);
        }
    }

    private static void applyBase64Texture(SkullMeta skull, String base64) {
        if (base64.isEmpty() || Bukkit.getServer() == null) {
            return;
        }
        UUID id = UUID.nameUUIDFromBytes(base64.getBytes(StandardCharsets.UTF_8));
        PlayerProfile profile = Bukkit.createProfile(id, "aether_head");
        profile.setProperty(new ProfileProperty("textures", base64));
        skull.setPlayerProfile(profile);
    }

    public static @Nullable Color parseHexColor(String hex) {
        String cleaned = hex.trim();
        if (cleaned.startsWith("#")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.length() != 6) {
            return null;
        }
        try {
            return Color.fromRGB(Integer.parseInt(cleaned, 16));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static boolean isFloat(String token) {
        try {
            Float.parseFloat(token);
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static String joinUntil(String[] parts, int endExclusive) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < endExclusive; i++) {
            if (i > 0) sb.append(':');
            sb.append(parts[i]);
        }
        return sb.toString();
    }

    public static ItemStack fromConfig(
            @Nullable GuiItemSpec spec,
            Material fallbackMaterial,
            @Nullable Component fallbackName,
            @Nullable List<Component> fallbackLore,
            boolean fallbackGlow,
            @Nullable java.util.UUID headOwner,
            TagResolver... resolvers
    ) {
        return fromSpec(
                spec,
                fallbackMaterial,
                fallbackName,
                fallbackLore,
                fallbackGlow,
                headOwner != null ? org.bukkit.Bukkit.getOfflinePlayer(headOwner) : null,
                resolvers
        );
    }

}
