package com.aether.item;

import com.aether.text.AetherText;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.ExternalPlaceholderBackend;
import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.DyeColor;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.block.banner.Pattern;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemRarity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ArmorMeta;
import org.bukkit.inventory.meta.BannerMeta;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.LeatherArmorMeta;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.bukkit.inventory.meta.trim.ArmorTrim;
import org.bukkit.potion.PotionType;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;

/**
 * Sparrow-free Adventure-friendly {@link ItemStack} builder utilities for YAML-driven Paper 1.21.4+
 * items and GUIs, with parsed {@link Sound} caching and placeholder normalization.
 */
public final class GuiItems {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static final ConcurrentHashMap<String, Sound> SOUND_CACHE = new ConcurrentHashMap<>();

    private GuiItems() {
    }

    public static void setExternalPlaceholderBackend(@Nullable ExternalPlaceholderBackend backend) {
        AetherText.setExternalPlaceholderBackend(backend);
    }

    public static @Nullable ExternalPlaceholderBackend externalPlaceholderBackend() {
        return AetherText.externalPlaceholderBackend();
    }

    public static @Nullable String applyExternalPlaceholders(@Nullable OfflinePlayer player, @Nullable String text) {
        return applyExternalPlaceholders(player, player instanceof Player p ? p : null, text);
    }

    public static @Nullable String applyExternalPlaceholders(
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            @Nullable String text
    ) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return AetherText.applyExternalPlaceholders(owner, viewer, text);
    }

    /**
     * Renders MiniMessage text with full external PlaceholderAPI support and Aether design-system tags.
     */
    public static Component mmWithPlaceholders(
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            @Nullable String template,
            TagResolver... resolvers
    ) {
        if (template == null || template.isEmpty()) {
            return Component.empty();
        }
        String normalized = normalizePlaceholders(template);
        return AetherText.renderFor(owner, viewer, normalized, resolvers)
                .decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    public static Component mmWithCompiled(
            CompiledPlaceholderTemplate compiled,
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            TagResolver... resolvers
    ) {
        if (compiled.raw().isEmpty()) {
            return Component.empty();
        }
        ExternalPlaceholderBackend backend = AetherText.externalPlaceholderBackend();
        MiniMessage mm = AetherText.miniMessage(viewer != null ? viewer.locale() : null);
        Component parsed;
        if (!compiled.isStatic() && backend != null && backend.isAvailable()) {
            parsed = compiled.renderComponent(backend, owner, viewer, mm, resolvers);
        } else {
            parsed = (resolvers == null || resolvers.length == 0)
                    ? mm.deserialize(compiled.raw())
                    : mm.deserialize(compiled.raw(), TagResolver.resolver(resolvers));
        }
        return parsed.decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    public static String normalizeTagKey(String key) {
        return key.trim().toLowerCase(Locale.ROOT).replace('.', '_');
    }

    public static String normalizePlaceholders(String input) {
        if (input == null || input.indexOf('{') < 0) {
            return input;
        }
        int len = input.length();
        StringBuilder sb = new StringBuilder(len);
        int i = 0;
        while (i < len) {
            if (input.charAt(i) == '{') {
                int start = i + 1;
                int end = start;
                while (end < len && isPlaceholderChar(input.charAt(end))) {
                    end++;
                }
                if (end > start && end < len && input.charAt(end) == '}') {
                    sb.append('<').append(normalizeTagKey(input.substring(start, end))).append('>');
                    i = end + 1;
                    continue;
                }
            }
            sb.append(input.charAt(i));
            i++;
        }
        return sb.toString();
    }

    private static boolean isPlaceholderChar(char c) {
        return (c >= 'a' && c <= 'z')
                || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9')
                || c == '_'
                || c == '-'
                || c == '.';
    }

    public static Component mm(@Nullable String miniMessage, TagResolver... resolvers) {
        if (miniMessage == null || miniMessage.isEmpty()) {
            return Component.empty();
        }
        return AetherText.renderNoItalic(normalizePlaceholders(miniMessage), resolvers);
    }

    public static Component plain(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    /**
     * Resolves an Adventure display name for an arbitrary {@link ItemStack}: prefers its custom
     * display name and falls back to its translatable vanilla key.
     */
    public static Component resolveItemName(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return Component.empty();
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta != null && meta.hasDisplayName()) {
            Component custom = meta.displayName();
            if (custom != null) {
                return custom;
            }
        }
        return Component.translatable(stack.translationKey());
    }

    /**
     * Overlays MiniMessage display name and lore onto a clone of an existing {@link ItemStack}
     * while preserving all of its NBT/data components, model, enchantments, and trims.
     */
    public static ItemStack applyDisplayOverlay(
            ItemStack base,
            @Nullable String nameTemplate,
            @Nullable List<String> loreTemplates,
            TagResolver... resolvers
    ) {
        return applyDisplayOverlay(base, nameTemplate, loreTemplates, false, false, false, resolvers);
    }

    public static ItemStack applyDisplayOverlay(
            ItemStack base,
            @Nullable String nameTemplate,
            @Nullable List<String> loreTemplates,
            boolean appendLore,
            boolean glow,
            boolean hideTooltip,
            TagResolver... resolvers
    ) {
        ItemStack copy = base.clone();
        copy.editMeta(meta -> {
            if (nameTemplate != null) {
                meta.displayName(mm(nameTemplate, resolvers));
            }
            if (loreTemplates != null && !loreTemplates.isEmpty()) {
                List<Component> rendered = new ArrayList<>();
                if (appendLore && meta.hasLore() && meta.lore() != null) {
                    rendered.addAll(meta.lore());
                }
                for (String line : loreTemplates) {
                    if (line != null) {
                        rendered.add(mm(line, resolvers));
                    }
                }
                meta.lore(rendered);
            }
            if (glow) {
                meta.setEnchantmentGlintOverride(true);
            }
            if (hideTooltip) {
                meta.setHideTooltip(true);
            }
        });
        return copy;
    }

    public static boolean isDisplayStatic(@Nullable GuiItemSpec spec) {
        if (spec == null) {
            return true;
        }
        if (containsDynamicToken(spec.material())) {
            return false;
        }
        if (isDynamicHead(spec.head())) {
            return false;
        }
        if (containsDynamicToken(spec.name())) {
            return false;
        }
        for (String line : spec.lore()) {
            if (containsDynamicToken(line)) {
                return false;
            }
        }
        return true;
    }

    public static boolean isDynamicHead(@Nullable String head) {
        if (head == null || head.isBlank()) {
            return false;
        }
        String lower = head.trim().toLowerCase(Locale.ROOT);
        return lower.equals("mirror") || lower.equals("owner") || lower.equals("viewer")
                || lower.contains("{") || lower.contains("<") || lower.contains("%");
    }

    public static boolean containsDynamicToken(@Nullable String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        if (text.indexOf('{') >= 0) {
            return true;
        }
        if (text.contains("<lang:") || text.contains("<LANG:")) {
            return true;
        }
        return CompiledPlaceholderTemplate.hasPotentialToken(text);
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
                    "PLAYER_HEAD", 1, null, List.of(), glowing, false, null, null, spec, null, List.of(), null,
                    Map.of(), null, null, null, null, null, false, null, null, null,
                    List.of(), List.of(), List.of(), List.of(), List.of()
            );
            return fromSpec(itemSpec, Material.PLAYER_HEAD, name, lore, glowing, null);
        }
        GuiItemSpec itemSpec = new GuiItemSpec(
                spec, 1, null, List.of(), glowing, false, null, null, null, null, List.of(), null,
                Map.of(), null, null, null, null, null, false, null, null, null,
                List.of(), List.of(), List.of(), List.of(), List.of()
        );
        return fromSpec(itemSpec, fallback, name, lore, glowing, null);
    }

    public static ItemStack fromSpecWithFallbackIcon(
            @Nullable GuiItemSpec spec,
            @Nullable String iconSpecOverride,
            Material fallbackMaterial,
            @Nullable Component fallbackName,
            List<Component> fallbackLore,
            boolean fallbackGlow,
            @Nullable OfflinePlayer skullOwner,
            TagResolver... resolvers
    ) {
        boolean hasMaterialOverride = spec != null && spec.material() != null && !spec.material().isBlank();
        boolean hasHeadOverride = spec != null && spec.head() != null && !spec.head().isBlank();
        if (!hasMaterialOverride && !hasHeadOverride && iconSpecOverride != null && !iconSpecOverride.isBlank()) {
            String trimmed = iconSpecOverride.trim();
            boolean isHead = trimmed.startsWith("head:") || trimmed.startsWith("base64:") || trimmed.startsWith("player:");
            GuiItemSpec effective = spec == null
                    ? new GuiItemSpec(
                            isHead ? "PLAYER_HEAD" : trimmed, 1, null, List.of(), fallbackGlow, false,
                            null, null, isHead ? trimmed : null, null, List.of(), null,
                            Map.of(), null, null, null, null, null, false, null, null, null,
                            List.of(), List.of(), List.of(), List.of(), List.of())
                    : spec.withFallbackIcon(isHead ? "PLAYER_HEAD" : trimmed, isHead ? trimmed : null, fallbackGlow);
            return fromSpec(effective, isHead ? Material.PLAYER_HEAD : fallbackMaterial,
                    fallbackName, fallbackLore, fallbackGlow, skullOwner, resolvers);
        }
        return fromSpec(spec, fallbackMaterial, fallbackName, fallbackLore, fallbackGlow, skullOwner, resolvers);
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
        int amount = spec != null ? spec.amount() : 1;
        Player viewer = skullOwner instanceof Player p ? p : null;
        String rawMat = spec != null ? applyExternalPlaceholders(skullOwner, viewer, spec.material()) : null;
        ItemStack customBase = resolveCustomItem(rawMat, resolvers);
        ItemStack stack;
        if (customBase != null) {
            stack = customBase.clone();
            stack.setAmount(amount);
        } else {
            Material mat = resolveMaterial(rawMat, fallbackMaterial, resolvers);
            stack = new ItemStack(mat, amount);
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }

        if (spec != null && spec.name() != null) {
            meta.displayName(mmWithPlaceholders(skullOwner, viewer, spec.name(), resolvers));
        } else if (fallbackName != null) {
            meta.displayName(fallbackName);
        }

        if (spec != null && !spec.lore().isEmpty()) {
            List<Component> lore = new ArrayList<>(spec.lore().size());
            for (String line : spec.lore()) {
                lore.add(mmWithPlaceholders(skullOwner, viewer, line, resolvers));
            }
            meta.lore(lore);
        } else if (fallbackLore != null && !fallbackLore.isEmpty()) {
            meta.lore(fallbackLore);
        }

        if (spec != null && spec.glintOverride() != null) {
            meta.setEnchantmentGlintOverride(spec.glintOverride());
        } else {
            boolean glow = (spec != null && spec.glow()) || fallbackGlow;
            if (glow) {
                meta.setEnchantmentGlintOverride(true);
            }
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
        if (spec != null) {
            applyModernComponents(meta, spec);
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
            applySkull(skull, spec != null ? spec.head() : null, skullOwner, resolvers);
        }
        if (spec != null && !spec.enchantments().isEmpty() && Bukkit.getServer() != null) {
            applyEnchantments(meta, spec.enchantments());
        }
        if (spec != null && spec.trimMaterial() != null && spec.trimPattern() != null
                && meta instanceof ArmorMeta armorMeta && Bukkit.getServer() != null) {
            applyArmorTrim(armorMeta, spec.trimMaterial(), spec.trimPattern());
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

    static void applyModernComponents(ItemMeta meta, GuiItemSpec spec) {
        if (spec.hasFullCustomModelData()) {
            CustomModelDataComponent cmd = meta.getCustomModelDataComponent();
            if (!spec.customModelFloats().isEmpty()) {
                cmd.setFloats(spec.customModelFloats());
            } else if (spec.customModelData() != null) {
                cmd.setFloats(List.of(spec.customModelData().floatValue()));
            }
            if (!spec.customModelFlags().isEmpty()) {
                cmd.setFlags(spec.customModelFlags());
            }
            if (!spec.customModelStrings().isEmpty()) {
                cmd.setStrings(spec.customModelStrings());
            }
            if (!spec.customModelColors().isEmpty()) {
                List<Color> colors = new ArrayList<>(spec.customModelColors().size());
                for (String rawCol : spec.customModelColors()) {
                    Color parsed = rawCol != null ? parseHexColor(rawCol) : null;
                    if (parsed != null) colors.add(parsed);
                }
                if (!colors.isEmpty()) {
                    cmd.setColors(colors);
                }
            }
            meta.setCustomModelDataComponent(cmd);
        } else if (spec.customModelData() != null) {
            CustomModelDataComponent cmd = meta.getCustomModelDataComponent();
            cmd.setFloats(List.of(spec.customModelData().floatValue()));
            meta.setCustomModelDataComponent(cmd);
        }
        if (spec.tooltipStyle() != null && !spec.tooltipStyle().isBlank()) {
            NamespacedKey styleKey = NamespacedKey.fromString(spec.tooltipStyle().trim().toLowerCase(Locale.ROOT));
            if (styleKey != null) {
                meta.setTooltipStyle(styleKey);
            }
        }
        if (spec.rarity() != null && !spec.rarity().isBlank()) {
            try {
                meta.setRarity(ItemRarity.valueOf(spec.rarity().trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (spec.unbreakable()) {
            meta.setUnbreakable(true);
        }
        if (spec.maxStackSize() != null) {
            meta.setMaxStackSize(spec.maxStackSize());
        } else if (spec.amount() > 64) {
            meta.setMaxStackSize(Math.min(99, spec.amount()));
        }
        if (spec.damage() != null && spec.damage() > 0 && meta instanceof Damageable damageable) {
            damageable.setDamage(spec.damage());
        }
        if (spec.potionType() != null && !spec.potionType().isBlank() && meta instanceof PotionMeta potionMeta) {
            try {
                potionMeta.setBasePotionType(PotionType.valueOf(spec.potionType().trim().toUpperCase(Locale.ROOT).replace('-', '_')));
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (!spec.bannerPatterns().isEmpty() && meta instanceof BannerMeta bannerMeta && Bukkit.getServer() != null) {
            var patternReg = RegistryAccess.registryAccess().getRegistry(RegistryKey.BANNER_PATTERN);
            if (patternReg != null) {
                for (String rawPattern : spec.bannerPatterns()) {
                    if (rawPattern == null || rawPattern.isBlank()) {
                        continue;
                    }
                    String[] parts = rawPattern.trim().split(":", 2);
                    if (parts.length != 2) {
                        continue;
                    }
                    try {
                        DyeColor dye = DyeColor.valueOf(parts[0].trim().toUpperCase(Locale.ROOT).replace('-', '_'));
                        NamespacedKey patKey = NamespacedKey.fromString(parts[1].trim().toLowerCase(Locale.ROOT));
                        var patType = patKey != null ? patternReg.get(patKey) : null;
                        if (patType != null) {
                            bannerMeta.addPattern(new Pattern(dye, patType));
                        }
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
        }
    }

    public static @Nullable ItemStack resolveCustomItem(@Nullable String name, TagResolver... resolvers) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String candidate = name.trim();
        if ((candidate.indexOf('{') >= 0 || candidate.indexOf('<') >= 0) && resolvers != null && resolvers.length > 0) {
            String resolved = PLAIN.serialize(mm(candidate, resolvers)).trim();
            if (resolved.isEmpty() || resolved.indexOf('{') >= 0 || resolved.indexOf('<') >= 0) {
                return null;
            }
            candidate = resolved;
        } else if (candidate.indexOf('{') >= 0 || candidate.indexOf('<') >= 0) {
            return null;
        }
        return CustomItemRegistry.build(candidate);
    }

    static void applyEnchantments(ItemMeta meta, Map<String, Integer> enchantments) {
        if (enchantments == null || enchantments.isEmpty() || Bukkit.getServer() == null) {
            return;
        }
        var registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT);
        if (registry == null) {
            return;
        }
        for (Map.Entry<String, Integer> entry : enchantments.entrySet()) {
            NamespacedKey ns = NamespacedKey.fromString(entry.getKey().trim().toLowerCase(Locale.ROOT));
            Enchantment ench = ns != null ? registry.get(ns) : null;
            if (ench != null) {
                meta.addEnchant(ench, entry.getValue(), true);
            }
        }
    }

    static void applyArmorTrim(ArmorMeta armorMeta, @Nullable String trimMaterial, @Nullable String trimPattern) {
        if (trimMaterial == null || trimPattern == null || Bukkit.getServer() == null) {
            return;
        }
        NamespacedKey matKey = NamespacedKey.fromString(trimMaterial.trim().toLowerCase(Locale.ROOT));
        NamespacedKey patKey = NamespacedKey.fromString(trimPattern.trim().toLowerCase(Locale.ROOT));
        var matReg = RegistryAccess.registryAccess().getRegistry(RegistryKey.TRIM_MATERIAL);
        var patReg = RegistryAccess.registryAccess().getRegistry(RegistryKey.TRIM_PATTERN);
        var trimMat = (matKey != null && matReg != null) ? matReg.get(matKey) : null;
        var trimPat = (patKey != null && patReg != null) ? patReg.get(patKey) : null;
        if (trimMat != null && trimPat != null) {
            armorMeta.setTrim(new ArmorTrim(trimMat, trimPat));
        }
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
        return parseSound(trimmed, Sound.Source.MASTER);
    }

    public static @Nullable Sound parseSound(String trimmed, Sound.Source defaultSource) {
        try {
            if (trimmed == null || trimmed.isBlank()) {
                return null;
            }
            String lowerCheck = trimmed.trim().toLowerCase(Locale.ROOT);
            if ("none".equals(lowerCheck) || "off".equals(lowerCheck) || "silent".equals(lowerCheck) || "disabled".equals(lowerCheck)) {
                return null;
            }
            String keyStr;
            float volume = 0.8f;
            float pitch = 1.0f;
            Sound.Source source = defaultSource != null ? defaultSource : Sound.Source.MASTER;
            if (trimmed.indexOf(';') >= 0) {
                String[] parts = trimmed.split(";");
                keyStr = parts[0].trim();
                boolean sourceFirst = false;
                if (parts.length >= 2) {
                    if (isFloat(parts[1].trim())) volume = Float.parseFloat(parts[1].trim());
                    else {
                        Sound.Source parsedSrc = parseSoundSource(parts[1]);
                        if (parsedSrc != null) {
                            source = parsedSrc;
                            sourceFirst = true;
                        }
                    }
                }
                if (parts.length >= 3) {
                    if (isFloat(parts[2].trim())) {
                        float val = Float.parseFloat(parts[2].trim());
                        if (sourceFirst) volume = val;
                        else pitch = val;
                    } else {
                        Sound.Source parsedSrc = parseSoundSource(parts[2]);
                        if (parsedSrc != null) source = parsedSrc;
                    }
                }
                if (parts.length >= 4) {
                    if (sourceFirst && isFloat(parts[3].trim())) {
                        pitch = Float.parseFloat(parts[3].trim());
                    } else {
                        Sound.Source parsedSrc = parseSoundSource(parts[3]);
                        if (parsedSrc != null) source = parsedSrc;
                    }
                }
            } else {
                String[] parts = trimmed.split(":");
                int end = parts.length;
                if (end >= 2) {
                    Sound.Source parsedSrc = parseSoundSource(parts[end - 1]);
                    if (parsedSrc != null) {
                        source = parsedSrc;
                        end--;
                    }
                }
                if (end >= 3 && isFloat(parts[end - 1]) && isFloat(parts[end - 2])) {
                    pitch = Float.parseFloat(parts[end - 1].trim());
                    volume = Float.parseFloat(parts[end - 2].trim());
                    keyStr = joinUntil(parts, end - 2);
                } else if (end >= 2 && isFloat(parts[end - 1])) {
                    volume = Float.parseFloat(parts[end - 1].trim());
                    keyStr = joinUntil(parts, end - 1);
                } else {
                    keyStr = joinUntil(parts, end);
                }
            }
            if (keyStr.isEmpty()) {
                return null;
            }
            String normalized = keyStr.trim().toLowerCase(Locale.ROOT);
            Key key = normalized.contains(":") ? Key.key(normalized) : Key.key("minecraft", normalized);
            return Sound.sound(key, source, volume, pitch);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static @Nullable Sound.Source parseSoundSource(@Nullable String token) {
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

    public static Material resolveMaterial(@Nullable String name, Material fallback, TagResolver... resolvers) {
        if (name == null || name.isBlank()) {
            return fallback;
        }
        String candidate = name.trim();
        if (candidate.toLowerCase(Locale.ROOT).startsWith("head:")) {
            return Material.PLAYER_HEAD;
        }
        if ((candidate.indexOf('{') >= 0 || candidate.indexOf('<') >= 0) && resolvers != null && resolvers.length > 0) {
            String resolved = PLAIN.serialize(mm(candidate, resolvers)).trim();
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

    static void applySkull(SkullMeta skull, @Nullable String headSpec, @Nullable OfflinePlayer fallbackOwner, TagResolver... resolvers) {
        if (headSpec != null && !headSpec.isBlank()) {
            Player viewer = fallbackOwner instanceof Player p ? p : null;
            String trimmed = applyExternalPlaceholders(fallbackOwner, viewer, headSpec.trim());
            if (trimmed == null) {
                trimmed = "";
            }
            if ((trimmed.indexOf('{') >= 0 || trimmed.indexOf('<') >= 0) && resolvers != null && resolvers.length > 0) {
                String resolved = PLAIN.serialize(mm(trimmed, resolvers)).trim();
                if (!resolved.isEmpty() && resolved.indexOf('{') < 0 && resolved.indexOf('<') < 0) {
                    trimmed = resolved;
                } else {
                    trimmed = "";
                }
            }
            if (!trimmed.isEmpty()) {
                if (trimmed.startsWith("head:")) {
                    trimmed = trimmed.substring("head:".length()).trim();
                }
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
                if (trimmed.length() > 32 && !trimmed.contains(" ")) {
                    applyBase64Texture(skull, trimmed);
                    return;
                }
                if (!trimmed.equalsIgnoreCase("mirror") && !trimmed.equalsIgnoreCase("owner")
                        && !trimmed.equalsIgnoreCase("viewer") && trimmed.length() <= 16
                        && Bukkit.getServer() != null) {
                    skull.setPlayerProfile(Bukkit.createProfile(trimmed));
                    return;
                }
            }
        }
        if (fallbackOwner != null) {
            applyOwnerProfile(skull, fallbackOwner);
        }
    }

    static void applyOwnerProfile(SkullMeta skull, OfflinePlayer owner) {
        skull.setPlayerProfile(owner.getPlayerProfile());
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
        if (cleaned.contains(",")) {
            String[] parts = cleaned.split(",");
            if (parts.length == 3) {
                try {
                    int r = Math.max(0, Math.min(255, Integer.parseInt(parts[0].trim())));
                    int g = Math.max(0, Math.min(255, Integer.parseInt(parts[1].trim())));
                    int b = Math.max(0, Math.min(255, Integer.parseInt(parts[2].trim())));
                    return Color.fromRGB(r, g, b);
                } catch (NumberFormatException ignored) {
                }
            }
        }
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
}
