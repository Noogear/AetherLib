package com.aether.gui.item;

import com.aether.config.paper.MessageBundle;
import com.aether.gui.menu.MenuIconSpec;
import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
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
import java.util.Objects;
import java.util.UUID;

/**
 * Startup-compiled item blueprint eliminating runtime {@link Material#matchMaterial},
 * {@link NamespacedKey#fromString}, hex color parsing, {@link ItemFlag#valueOf}, and static
 * MiniMessage deserialization during GUI rendering.
 *
 * <p>At compile time, all static properties are resolved once; on first render (when the Bukkit
 * server is active), a reusable {@link ItemStack} prototype is baked once and subsequently cloned
 * with only dynamic name/lore/skull fields updated.
 */
public final class CompiledItemTemplate {

    private final Material material;
    private final int amount;
    private final boolean glow;
    private final boolean hideTooltip;
    private final @Nullable NamespacedKey itemModel;
    private final @Nullable Integer customModelData;
    private final @Nullable Color color;
    private final ItemFlag[] itemFlags;
    private final @Nullable String rawHead;
    private final boolean dynamicHead;
    private final @Nullable Sound clickSound;

    private final @Nullable Component staticName;
    private final @Nullable String dynamicNameTemplate;
    private final @Nullable List<Component> staticLore;
    private final List<CompiledLoreLine> loreLines;
    private final boolean fullyStatic;

    private volatile @Nullable ItemStack bakedPrototype;

    private CompiledItemTemplate(
            Material material,
            int amount,
            boolean glow,
            boolean hideTooltip,
            @Nullable NamespacedKey itemModel,
            @Nullable Integer customModelData,
            @Nullable Color color,
            ItemFlag[] itemFlags,
            @Nullable String rawHead,
            boolean dynamicHead,
            @Nullable Sound clickSound,
            @Nullable Component staticName,
            @Nullable String dynamicNameTemplate,
            @Nullable List<Component> staticLore,
            List<CompiledLoreLine> loreLines
    ) {
        this.material = material;
        this.amount = amount;
        this.glow = glow;
        this.hideTooltip = hideTooltip;
        this.itemModel = itemModel;
        this.customModelData = customModelData;
        this.color = color;
        this.itemFlags = itemFlags;
        this.rawHead = rawHead;
        this.dynamicHead = dynamicHead;
        this.clickSound = clickSound;
        this.staticName = staticName;
        this.dynamicNameTemplate = dynamicNameTemplate;
        this.staticLore = staticLore;
        this.loreLines = loreLines;
        this.fullyStatic = !dynamicHead && dynamicNameTemplate == null && staticLore != null;
    }

    public static CompiledItemTemplate compile(GuiItemSpec spec, Material fallbackMaterial) {
        Objects.requireNonNull(spec, "spec");
        Material mat = GuiItems.resolveMaterial(spec.material(), fallbackMaterial);
        int amt = spec.amount();

        NamespacedKey modelKey = (spec.itemModel() != null && !spec.itemModel().isBlank())
                ? NamespacedKey.fromString(spec.itemModel().trim().toLowerCase(Locale.ROOT))
                : null;
        Color parsedColor = (spec.color() != null && !spec.color().isBlank())
                ? GuiItems.parseHexColor(spec.color())
                : null;

        List<ItemFlag> flagList = new ArrayList<>(spec.itemFlags().size());
        for (String flagName : spec.itemFlags()) {
            if (flagName == null || flagName.isBlank()) continue;
            try {
                flagList.add(ItemFlag.valueOf(flagName.trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ignored) {
            }
        }
        ItemFlag[] flags = flagList.toArray(ItemFlag[]::new);

        String head = (spec.head() != null && !spec.head().isBlank()) ? spec.head().trim() : null;
        boolean isDynHead = head != null && !MenuIconSpec.isDisplayStatic(
                new GuiItemSpec(null, 1, null, List.of(), false, false, null, null, head, null, List.of(), null, java.util.Map.of(), null, null)
        );

        Sound sound = (spec.clickSound() != null && !spec.clickSound().isBlank())
                ? GuiItems.parseSound(spec.clickSound().trim())
                : null;

        Component staticName = null;
        String dynName = null;
        if (spec.name() != null) {
            if (hasDynamicTokens(spec.name())) {
                dynName = MessageBundle.normalizePlaceholders(spec.name());
            } else {
                staticName = GuiItems.mm(spec.name());
            }
        }

        List<CompiledLoreLine> compiledLines = new ArrayList<>(spec.lore().size());
        boolean allStaticLore = true;
        for (String line : spec.lore()) {
            if (line == null) continue;
            if (hasDynamicTokens(line)) {
                allStaticLore = false;
                compiledLines.add(new CompiledLoreLine(null, MessageBundle.normalizePlaceholders(line)));
            } else {
                compiledLines.add(new CompiledLoreLine(GuiItems.mm(line), null));
            }
        }
        List<Component> frozenStaticLore = null;
        if (allStaticLore) {
            List<Component> list = new ArrayList<>(compiledLines.size());
            for (CompiledLoreLine cl : compiledLines) {
                list.add(cl.staticLine);
            }
            frozenStaticLore = List.copyOf(list);
        }

        return new CompiledItemTemplate(
                mat, amt, spec.glow(), spec.hideTooltip(), modelKey, spec.customModelData(),
                parsedColor, flags, head, isDynHead, sound, staticName, dynName,
                frozenStaticLore, List.copyOf(compiledLines)
        );
    }

    public Material material() {
        return material;
    }

    public boolean isFullyStatic() {
        return fullyStatic;
    }

    public @Nullable Sound clickSound() {
        return clickSound;
    }

    public int staticLoreLineCount() {
        int count = 0;
        for (CompiledLoreLine line : loreLines) {
            if (line.staticLine != null) count++;
        }
        return count;
    }

    public int dynamicLoreLineCount() {
        int count = 0;
        for (CompiledLoreLine line : loreLines) {
            if (line.dynamicTemplate != null) count++;
        }
        return count;
    }

    public ItemStack render(@Nullable OfflinePlayer skullOwner, TagResolver... resolvers) {
        ItemStack proto = getOrBakePrototype();
        if (fullyStatic) {
            return proto;
        }
        ItemStack copy = proto.clone();
        ItemMeta meta = copy.getItemMeta();
        if (meta == null) {
            return copy;
        }
        if (dynamicNameTemplate != null) {
            meta.displayName(GuiItems.mm(dynamicNameTemplate, resolvers));
        }
        if (staticLore == null && !loreLines.isEmpty()) {
            List<Component> renderedLore = new ArrayList<>(loreLines.size());
            for (int i = 0, n = loreLines.size(); i < n; i++) {
                CompiledLoreLine line = loreLines.get(i);
                renderedLore.add(line.staticLine != null
                        ? line.staticLine
                        : GuiItems.mm(line.dynamicTemplate, resolvers));
            }
            meta.lore(renderedLore);
        }
        if (dynamicHead && meta instanceof SkullMeta skull && skullOwner != null) {
            skull.setOwningPlayer(skullOwner);
        }
        copy.setItemMeta(meta);
        return copy;
    }

    private ItemStack getOrBakePrototype() {
        ItemStack cached = this.bakedPrototype;
        if (cached != null) {
            return cached;
        }
        synchronized (this) {
            if (this.bakedPrototype != null) {
                return this.bakedPrototype;
            }
            ItemStack stack = new ItemStack(material, amount);
            ItemMeta meta = stack.getItemMeta();
            if (meta != null) {
                if (staticName != null) {
                    meta.displayName(staticName);
                }
                if (staticLore != null && !staticLore.isEmpty()) {
                    meta.lore(staticLore);
                }
                if (glow) {
                    meta.setEnchantmentGlintOverride(true);
                }
                if (hideTooltip) {
                    meta.setHideTooltip(true);
                }
                if (itemModel != null) {
                    meta.setItemModel(itemModel);
                }
                if (customModelData != null) {
                    CustomModelDataComponent cmd = meta.getCustomModelDataComponent();
                    cmd.setFloats(List.of(customModelData.floatValue()));
                    meta.setCustomModelDataComponent(cmd);
                }
                if (color != null) {
                    if (meta instanceof LeatherArmorMeta leather) {
                        leather.setColor(color);
                    } else if (meta instanceof PotionMeta potion) {
                        potion.setColor(color);
                    } else if (meta instanceof MapMeta mapMeta) {
                        mapMeta.setColor(color);
                    }
                }
                if (!dynamicHead && rawHead != null && meta instanceof SkullMeta skull) {
                    applyStaticSkull(skull, rawHead);
                }
                if (itemFlags.length > 0) {
                    meta.addItemFlags(itemFlags);
                }
                stack.setItemMeta(meta);
            }
            this.bakedPrototype = stack;
            return stack;
        }
    }

    private static void applyStaticSkull(SkullMeta skull, String spec) {
        if (spec.startsWith("base64:") || spec.startsWith("head:")) {
            String b64 = spec.substring(spec.indexOf(':') + 1).trim();
            if (!b64.isEmpty()) {
                PlayerProfile profile = Bukkit.createProfile(UUID.nameUUIDFromBytes(b64.getBytes(StandardCharsets.UTF_8)));
                profile.setProperty(new ProfileProperty("textures", b64));
                skull.setPlayerProfile(profile);
            }
        } else if (spec.startsWith("player:")) {
            String name = spec.substring("player:".length()).trim();
            if (!name.isEmpty()) {
                skull.setPlayerProfile(Bukkit.createProfile(name));
            }
        } else if (spec.length() > 40 && !spec.contains(" ")) {
            PlayerProfile profile = Bukkit.createProfile(UUID.nameUUIDFromBytes(spec.getBytes(StandardCharsets.UTF_8)));
            profile.setProperty(new ProfileProperty("textures", spec));
            skull.setPlayerProfile(profile);
        }
    }

    private static boolean hasDynamicTokens(String text) {
        if (text.indexOf('{') >= 0) {
            return true;
        }
        int pct = text.indexOf('%');
        return pct >= 0 && text.indexOf('%', pct + 1) > pct;
    }

    private record CompiledLoreLine(@Nullable Component staticLine, @Nullable String dynamicTemplate) {
    }
}
