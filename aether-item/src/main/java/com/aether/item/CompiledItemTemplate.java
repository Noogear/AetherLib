package com.aether.item;

import com.aether.text.placeholder.CompiledPlaceholderTemplate;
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
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ArmorMeta;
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
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

/**
 * Startup-compiled item blueprint eliminating runtime {@link Material#matchMaterial},
 * {@link NamespacedKey#fromString}, hex color parsing, {@link ItemFlag#valueOf}, and static
 * MiniMessage deserialization during rendering.
 *
 * <p>Supports dynamic {@code material} templates (e.g. {@code "{status_material}"}), dynamic skull
 * specs, multi-line lore list placeholders, enchantments, and armor trims.
 */
public final class CompiledItemTemplate {

    private final GuiItemSpec sourceSpec;
    private final Material material;
    private final @Nullable String staticCustomMaterial;
    private final boolean hasExplicitMaterial;
    private final @Nullable String dynamicMaterialTemplate;
    private final @Nullable CompiledPlaceholderTemplate compiledMaterialPlaceholders;
    private final Material fallbackMaterial;
    private final int amount;
    private final boolean glow;
    private final boolean hideTooltip;
    private final @Nullable NamespacedKey itemModel;
    private final @Nullable Integer customModelData;
    private final @Nullable Color color;
    private final ItemFlag[] itemFlags;
    private final Map<String, Integer> enchantments;
    private final @Nullable String trimMaterial;
    private final @Nullable String trimPattern;
    private final @Nullable String rawHead;
    private final boolean dynamicHead;
    private final @Nullable Sound clickSound;

    private final @Nullable Component staticName;
    private final @Nullable String dynamicNameTemplate;
    private final @Nullable CompiledPlaceholderTemplate compiledNamePlaceholders;
    private final @Nullable String rawName;
    private final @Nullable List<Component> staticLore;
    private final List<CompiledLoreLine> loreLines;
    private final boolean fullyStatic;

    private volatile @Nullable ItemStack bakedPrototype;
    private final ConcurrentHashMap<Locale, LocalizedTemplate> localizedCache = new ConcurrentHashMap<>(4);

    private static final int MAX_LOCALIZED_CACHE = 32;

    private CompiledItemTemplate(
            GuiItemSpec sourceSpec,
            Material material,
            @Nullable String staticCustomMaterial,
            boolean hasExplicitMaterial,
            @Nullable String dynamicMaterialTemplate,
            Material fallbackMaterial,
            int amount,
            boolean glow,
            boolean hideTooltip,
            @Nullable NamespacedKey itemModel,
            @Nullable Integer customModelData,
            @Nullable Color color,
            ItemFlag[] itemFlags,
            Map<String, Integer> enchantments,
            @Nullable String trimMaterial,
            @Nullable String trimPattern,
            @Nullable String rawHead,
            boolean dynamicHead,
            @Nullable Sound clickSound,
            @Nullable Component staticName,
            @Nullable String dynamicNameTemplate,
            @Nullable String rawName,
            @Nullable List<Component> staticLore,
            List<CompiledLoreLine> loreLines
    ) {
        this.sourceSpec = sourceSpec;
        this.material = material;
        this.staticCustomMaterial = staticCustomMaterial;
        this.hasExplicitMaterial = hasExplicitMaterial;
        this.dynamicMaterialTemplate = dynamicMaterialTemplate;
        this.compiledMaterialPlaceholders = dynamicMaterialTemplate != null
                ? CompiledPlaceholderTemplate.compile(dynamicMaterialTemplate)
                : null;
        this.fallbackMaterial = fallbackMaterial;
        this.amount = amount;
        this.glow = glow;
        this.hideTooltip = hideTooltip;
        this.itemModel = itemModel;
        this.customModelData = customModelData;
        this.color = color;
        this.itemFlags = itemFlags;
        this.enchantments = enchantments;
        this.trimMaterial = trimMaterial;
        this.trimPattern = trimPattern;
        this.rawHead = rawHead;
        this.dynamicHead = dynamicHead;
        this.clickSound = clickSound;
        this.staticName = staticName;
        this.dynamicNameTemplate = dynamicNameTemplate;
        this.compiledNamePlaceholders = dynamicNameTemplate != null
                ? CompiledPlaceholderTemplate.compile(dynamicNameTemplate)
                : null;
        this.rawName = rawName;
        this.staticLore = staticLore;
        this.loreLines = loreLines;
        this.fullyStatic = dynamicMaterialTemplate == null && !dynamicHead && dynamicNameTemplate == null && staticLore != null;
    }

    public static CompiledItemTemplate compile(GuiItemSpec spec, Material fallbackMaterial) {
        Objects.requireNonNull(spec, "spec");
        String rawMat = spec.material();
        boolean explicitMat = rawMat != null && !rawMat.isBlank();
        boolean dynMat = explicitMat && GuiItems.containsDynamicToken(rawMat)
                && !rawMat.trim().toLowerCase(Locale.ROOT).startsWith("head:");
        String staticCustomMat = (!dynMat && explicitMat && CustomItemRegistry.hasPrefix(rawMat.trim()))
                ? rawMat.trim()
                : null;
        Material mat = dynMat ? fallbackMaterial : GuiItems.resolveMaterial(rawMat, fallbackMaterial);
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
        boolean isDynHead = head != null && GuiItems.isDynamicHead(head);

        Sound sound = (spec.clickSound() != null && !spec.clickSound().isBlank())
                ? GuiItems.parseSound(spec.clickSound().trim())
                : null;

        Component staticName = null;
        String dynName = null;
        if (spec.name() != null) {
            if (GuiItems.containsDynamicToken(spec.name())) {
                dynName = GuiItems.normalizePlaceholders(spec.name());
            } else {
                staticName = GuiItems.mm(spec.name());
            }
        }

        List<CompiledLoreLine> compiledLines = new ArrayList<>(spec.lore().size());
        boolean allStaticLore = true;
        for (String line : spec.lore()) {
            if (line == null) continue;
            if (GuiItems.containsDynamicToken(line)) {
                allStaticLore = false;
                String trimmed = line.trim();
                String expandKey = extractSingleExpansionKey(trimmed);
                String normalizedLine = GuiItems.normalizePlaceholders(line);
                compiledLines.add(new CompiledLoreLine(
                        null,
                        normalizedLine,
                        CompiledPlaceholderTemplate.compile(normalizedLine),
                        expandKey
                ));
            } else {
                compiledLines.add(new CompiledLoreLine(GuiItems.mm(line), null, null, null));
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
                spec, mat, staticCustomMat, explicitMat, dynMat ? rawMat.trim() : null, fallbackMaterial, amt,
                spec.glow(), spec.hideTooltip(), modelKey, spec.customModelData(),
                parsedColor, flags, spec.enchantments(), spec.trimMaterial(), spec.trimPattern(),
                head, isDynHead, sound, staticName, dynName, spec.name(),
                frozenStaticLore, List.copyOf(compiledLines)
        );
    }

    public Material material() {
        return material;
    }

    public boolean hasExplicitMaterial() {
        return hasExplicitMaterial;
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

    public void clearLocalizedCache() {
        localizedCache.clear();
    }

    public ItemStack renderLocalized(
            @Nullable OfflinePlayer skullOwner,
            @Nullable Player viewer,
            @Nullable Locale locale,
            @Nullable Map<String, List<String>> multiLineLore,
            @Nullable UnaryOperator<String> langExpander,
            TagResolver... resolvers
    ) {
        return renderOntoLocalized(null, false, skullOwner, viewer, locale, multiLineLore, langExpander, resolvers);
    }

    /**
     * Per-Locale secondary pre-compiled rendering path (Plan 2 P1): expands {@code <lang:...>} tokens
     * once per {@link Locale} and re-compiles the resulting {@link CompiledPlaceholderTemplate} and
     * static {@link Component}s so localized menus never bust the template cache.
     */
    public ItemStack renderOntoLocalized(
            @Nullable ItemStack prototype,
            boolean appendLore,
            @Nullable OfflinePlayer skullOwner,
            @Nullable Player viewer,
            @Nullable Locale locale,
            @Nullable Map<String, List<String>> multiLineLore,
            @Nullable UnaryOperator<String> langExpander,
            TagResolver... resolvers
    ) {
        if (locale == null || langExpander == null) {
            return renderOnto(prototype, appendLore, skullOwner, viewer, multiLineLore, langExpander, resolvers);
        }
        if (fullyStatic && (prototype == null || prototype.getType().isAir() || hasExplicitMaterial)
                && (multiLineLore == null || multiLineLore.isEmpty())) {
            return getOrBakePrototype();
        }
        LocalizedTemplate localized = localizedCache.get(locale);
        if (localized == null) {
            if (localizedCache.size() >= MAX_LOCALIZED_CACHE) {
                localizedCache.clear();
            }
            localized = localizedCache.computeIfAbsent(locale, ignored -> compileLocalized(langExpander));
        }
        return renderWithLocalized(localized, prototype, appendLore, skullOwner, viewer, multiLineLore, langExpander, resolvers);
    }

    private LocalizedTemplate compileLocalized(UnaryOperator<String> langExpander) {
        String locMat = dynamicMaterialTemplate != null ? langExpander.apply(dynamicMaterialTemplate) : null;
        CompiledPlaceholderTemplate locMatCompiled = locMat != null ? CompiledPlaceholderTemplate.compile(locMat) : null;

        Component locStaticName = staticName;
        String locDynName = null;
        CompiledPlaceholderTemplate locNameCompiled = null;
        if (dynamicNameTemplate != null) {
            String expanded = langExpander.apply(dynamicNameTemplate);
            String normalized = GuiItems.normalizePlaceholders(expanded);
            if (!GuiItems.containsDynamicToken(normalized)) {
                locStaticName = GuiItems.mm(normalized);
            } else {
                locDynName = normalized;
                locNameCompiled = CompiledPlaceholderTemplate.compile(normalized);
            }
        }

        List<CompiledLoreLine> locLines = new ArrayList<>(loreLines.size());
        boolean allStatic = true;
        for (int i = 0, n = loreLines.size(); i < n; i++) {
            CompiledLoreLine line = loreLines.get(i);
            if (line.staticLine != null) {
                locLines.add(line);
            } else if (line.expansionKey != null) {
                allStatic = false;
                locLines.add(line);
            } else if (line.dynamicTemplate != null) {
                String expanded = langExpander.apply(line.dynamicTemplate);
                if (expanded.isEmpty() && !line.dynamicTemplate.isEmpty()) {
                    continue;
                }
                if (expanded.indexOf('\n') >= 0) {
                    String[] parts = expanded.split("\n", -1);
                    for (String part : parts) {
                        String norm = GuiItems.normalizePlaceholders(part);
                        if (!GuiItems.containsDynamicToken(norm)) {
                            locLines.add(new CompiledLoreLine(GuiItems.mm(norm), null, null, null));
                        } else {
                            allStatic = false;
                            locLines.add(new CompiledLoreLine(null, norm, CompiledPlaceholderTemplate.compile(norm), null));
                        }
                    }
                } else {
                    String norm = GuiItems.normalizePlaceholders(expanded);
                    if (!GuiItems.containsDynamicToken(norm)) {
                        locLines.add(new CompiledLoreLine(GuiItems.mm(norm), null, null, null));
                    } else {
                        allStatic = false;
                        locLines.add(new CompiledLoreLine(null, norm, CompiledPlaceholderTemplate.compile(norm), null));
                    }
                }
            }
        }
        List<Component> frozenLore = null;
        if (allStatic) {
            List<Component> list = new ArrayList<>(locLines.size());
            for (CompiledLoreLine cl : locLines) {
                list.add(cl.staticLine);
            }
            frozenLore = List.copyOf(list);
        }
        boolean locFullyStatic = locMat == null && !dynamicHead && locDynName == null && frozenLore != null;
        return new LocalizedTemplate(locMat, locMatCompiled, locStaticName, locDynName, locNameCompiled,
                frozenLore, List.copyOf(locLines), locFullyStatic);
    }

    private ItemStack renderWithLocalized(
            LocalizedTemplate loc,
            @Nullable ItemStack prototype,
            boolean appendLore,
            @Nullable OfflinePlayer skullOwner,
            @Nullable Player viewer,
            @Nullable Map<String, List<String>> multiLineLore,
            UnaryOperator<String> langExpander,
            TagResolver... resolvers
    ) {
        boolean hasMultiLine = multiLineLore != null && !multiLineLore.isEmpty();
        boolean usePrototype = prototype != null && !prototype.getType().isAir() && !hasExplicitMaterial;
        if (!usePrototype && loc.fullyStatic && !hasMultiLine) {
            ItemStack baked = loc.bakedPrototype;
            if (baked == null) {
                baked = bakeLocalizedPrototype(loc);
                loc.bakedPrototype = baked;
            }
            return baked;
        }
        ItemStack copy;
        if (usePrototype) {
            copy = prototype.clone();
        } else if (loc.dynamicMaterial != null) {
            String matExpr = loc.dynamicMaterial;
            if (loc.compiledMaterial != null && !loc.compiledMaterial.isStatic()) {
                matExpr = loc.compiledMaterial.evaluatePlain(GuiItems.externalPlaceholderBackend(), skullOwner, viewer);
            }
            ItemStack customResolved = GuiItems.resolveCustomItem(matExpr, resolvers);
            if (customResolved != null) {
                copy = bakeOntoStack(customResolved.clone());
            } else {
                ItemStack proto = getOrBakePrototype();
                Material resolvedMat = GuiItems.resolveMaterial(matExpr, fallbackMaterial, resolvers);
                copy = resolvedMat == proto.getType() ? proto.clone() : bakeForMaterial(resolvedMat);
            }
        } else {
            copy = getOrBakePrototype().clone();
        }
        ItemMeta meta = copy.getItemMeta();
        if (meta == null) {
            return copy;
        }
        if (loc.dynamicName != null && loc.compiledName != null) {
            meta.displayName(GuiItems.mmWithCompiled(loc.compiledName, skullOwner, viewer, resolvers));
        } else if (loc.staticName != null) {
            meta.displayName(loc.staticName);
        }
        if (!loc.loreLines.isEmpty()) {
            if (!usePrototype && loc.staticLore != null && !hasMultiLine) {
                meta.lore(loc.staticLore);
            } else {
                List<Component> renderedLore = new ArrayList<>(loc.loreLines.size() + 4);
                if (usePrototype && appendLore && meta.hasLore() && meta.lore() != null) {
                    renderedLore.addAll(meta.lore());
                }
                for (int i = 0, n = loc.loreLines.size(); i < n; i++) {
                    CompiledLoreLine line = loc.loreLines.get(i);
                    if (line.expansionKey != null && hasMultiLine && multiLineLore.containsKey(line.expansionKey)) {
                        List<String> expanded = multiLineLore.get(line.expansionKey);
                        if (expanded != null) {
                            for (String sub : expanded) {
                                if (sub != null) {
                                    String pre = langExpander.apply(sub);
                                    appendExpandedLines(renderedLore, pre, null, skullOwner, viewer, resolvers);
                                }
                            }
                        }
                        continue;
                    }
                    if (line.staticLine != null) {
                        renderedLore.add(line.staticLine);
                    } else if (line.compiledPlaceholders != null) {
                        renderedLore.add(GuiItems.mmWithCompiled(line.compiledPlaceholders, skullOwner, viewer, resolvers));
                    }
                }
                meta.lore(renderedLore);
            }
        }
        if (usePrototype) {
            if (sourceSpec.glintOverride() != null) {
                meta.setEnchantmentGlintOverride(sourceSpec.glintOverride());
            } else if (glow) {
                meta.setEnchantmentGlintOverride(true);
            }
            if (hideTooltip) {
                meta.setHideTooltip(true);
            }
            GuiItems.applyModernComponents(meta, sourceSpec);
            if (itemFlags.length > 0) {
                meta.addItemFlags(itemFlags);
            }
            if (!enchantments.isEmpty()) {
                GuiItems.applyEnchantments(meta, enchantments);
            }
        }
        if (dynamicHead && meta instanceof SkullMeta skull) {
            GuiItems.applySkull(skull, rawHead, skullOwner, resolvers);
        }
        copy.setItemMeta(meta);
        return copy;
    }

    private ItemStack bakeLocalizedPrototype(LocalizedTemplate loc) {
        ItemStack stack = getOrBakePrototype().clone();
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            if (loc.staticName != null) {
                meta.displayName(loc.staticName);
            }
            if (loc.staticLore != null && !loc.staticLore.isEmpty()) {
                meta.lore(loc.staticLore);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static final class LocalizedTemplate {
        final @Nullable String dynamicMaterial;
        final @Nullable CompiledPlaceholderTemplate compiledMaterial;
        final @Nullable Component staticName;
        final @Nullable String dynamicName;
        final @Nullable CompiledPlaceholderTemplate compiledName;
        final @Nullable List<Component> staticLore;
        final List<CompiledLoreLine> loreLines;
        final boolean fullyStatic;
        volatile @Nullable ItemStack bakedPrototype;

        LocalizedTemplate(
                @Nullable String dynamicMaterial,
                @Nullable CompiledPlaceholderTemplate compiledMaterial,
                @Nullable Component staticName,
                @Nullable String dynamicName,
                @Nullable CompiledPlaceholderTemplate compiledName,
                @Nullable List<Component> staticLore,
                List<CompiledLoreLine> loreLines,
                boolean fullyStatic
        ) {
            this.dynamicMaterial = dynamicMaterial;
            this.compiledMaterial = compiledMaterial;
            this.staticName = staticName;
            this.dynamicName = dynamicName;
            this.compiledName = compiledName;
            this.staticLore = staticLore;
            this.loreLines = loreLines;
            this.fullyStatic = fullyStatic;
        }
    }

    public ItemStack render(@Nullable OfflinePlayer skullOwner, TagResolver... resolvers) {
        return render(skullOwner, Map.of(), resolvers);
    }

    /**
     * Renders this template, expanding any standalone {@code {key}} lore lines whose key exists in
     * {@code multiLineLore} into multiple lore lines.
     */
    public ItemStack render(
            @Nullable OfflinePlayer skullOwner,
            @Nullable Map<String, List<String>> multiLineLore,
            TagResolver... resolvers
    ) {
        return render(skullOwner, multiLineLore, null, resolvers);
    }

    public ItemStack render(
            @Nullable OfflinePlayer skullOwner,
            @Nullable Map<String, List<String>> multiLineLore,
            @Nullable UnaryOperator<String> textPreprocessor,
            TagResolver... resolvers
    ) {
        return renderOnto(null, false, skullOwner, multiLineLore, textPreprocessor, resolvers);
    }

    /**
     * Renders this template onto an optional {@code prototype} {@link ItemStack} (preserving its
     * NBT/model/texture/stack size when this template has no explicit {@code material:}),
     * supporting {@code appendLore} and a {@code textPreprocessor} (e.g. {@code <lang:key>} expansion).
     */
    public ItemStack renderOnto(
            @Nullable ItemStack prototype,
            boolean appendLore,
            @Nullable OfflinePlayer skullOwner,
            @Nullable Map<String, List<String>> multiLineLore,
            @Nullable UnaryOperator<String> textPreprocessor,
            TagResolver... resolvers
    ) {
        return renderOnto(
                prototype,
                appendLore,
                skullOwner,
                skullOwner instanceof Player p ? p : null,
                multiLineLore,
                textPreprocessor,
                resolvers
        );
    }

    public ItemStack renderOnto(
            @Nullable ItemStack prototype,
            boolean appendLore,
            @Nullable OfflinePlayer skullOwner,
            @Nullable Player viewer,
            @Nullable Map<String, List<String>> multiLineLore,
            @Nullable UnaryOperator<String> textPreprocessor,
            TagResolver... resolvers
    ) {
        boolean hasMultiLine = multiLineLore != null && !multiLineLore.isEmpty();
        boolean usePrototype = prototype != null && !prototype.getType().isAir() && !hasExplicitMaterial;
        if (!usePrototype && fullyStatic && !hasMultiLine) {
            return getOrBakePrototype();
        }
        ItemStack copy;
        if (usePrototype) {
            copy = prototype.clone();
        } else {
            ItemStack proto = getOrBakePrototype();
            if (dynamicMaterialTemplate != null) {
                String matExpr = textPreprocessor != null ? textPreprocessor.apply(dynamicMaterialTemplate) : dynamicMaterialTemplate;
                if (matExpr.equals(dynamicMaterialTemplate) && compiledMaterialPlaceholders != null && !compiledMaterialPlaceholders.isStatic()) {
                    matExpr = compiledMaterialPlaceholders.evaluatePlain(GuiItems.externalPlaceholderBackend(), skullOwner, viewer);
                } else {
                    matExpr = GuiItems.applyExternalPlaceholders(skullOwner, viewer, matExpr);
                }
                ItemStack customResolved = GuiItems.resolveCustomItem(matExpr, resolvers);
                if (customResolved != null) {
                    copy = bakeOntoStack(customResolved.clone());
                } else {
                    Material resolvedMat = GuiItems.resolveMaterial(matExpr, fallbackMaterial, resolvers);
                    copy = resolvedMat == proto.getType() ? proto.clone() : bakeForMaterial(resolvedMat);
                }
            } else {
                copy = proto.clone();
            }
        }
        ItemMeta meta = copy.getItemMeta();
        if (meta == null) {
            return copy;
        }
        if (dynamicNameTemplate != null) {
            String expanded = textPreprocessor != null ? textPreprocessor.apply(dynamicNameTemplate) : dynamicNameTemplate;
            if (expanded.equals(dynamicNameTemplate) && compiledNamePlaceholders != null) {
                meta.displayName(GuiItems.mmWithCompiled(compiledNamePlaceholders, skullOwner, viewer, resolvers));
            } else {
                meta.displayName(GuiItems.mmWithPlaceholders(skullOwner, viewer, expanded, resolvers));
            }
        } else if (usePrototype && staticName != null) {
            meta.displayName(staticName);
        }
        if (!loreLines.isEmpty() && (usePrototype || staticLore == null || hasMultiLine)) {
            List<Component> renderedLore = new ArrayList<>(loreLines.size() + 4);
            if (usePrototype && appendLore && meta.hasLore() && meta.lore() != null) {
                renderedLore.addAll(meta.lore());
            }
            for (int i = 0, n = loreLines.size(); i < n; i++) {
                CompiledLoreLine line = loreLines.get(i);
                if (line.expansionKey != null && hasMultiLine && multiLineLore.containsKey(line.expansionKey)) {
                    List<String> expanded = multiLineLore.get(line.expansionKey);
                    if (expanded != null) {
                        for (String sub : expanded) {
                            if (sub != null) {
                                String pre = textPreprocessor != null ? textPreprocessor.apply(sub) : sub;
                                appendExpandedLines(renderedLore, pre, null, skullOwner, viewer, resolvers);
                            }
                        }
                    }
                    continue;
                }
                if (line.staticLine != null) {
                    renderedLore.add(line.staticLine);
                } else if (line.dynamicTemplate != null) {
                    String raw = line.dynamicTemplate;
                    String pre = textPreprocessor != null ? textPreprocessor.apply(raw) : raw;
                    if (pre.isEmpty() && textPreprocessor != null && !raw.isEmpty()) {
                        continue;
                    }
                    CompiledPlaceholderTemplate compiled = pre.equals(raw) ? line.compiledPlaceholders : null;
                    appendExpandedLines(renderedLore, pre, compiled, skullOwner, viewer, resolvers);
                }
            }
            meta.lore(renderedLore);
        }
        if (usePrototype) {
            if (sourceSpec.glintOverride() != null) {
                meta.setEnchantmentGlintOverride(sourceSpec.glintOverride());
            } else if (glow) {
                meta.setEnchantmentGlintOverride(true);
            }
            if (hideTooltip) {
                meta.setHideTooltip(true);
            }
            GuiItems.applyModernComponents(meta, sourceSpec);
            if (itemFlags.length > 0) {
                meta.addItemFlags(itemFlags);
            }
            if (!enchantments.isEmpty()) {
                GuiItems.applyEnchantments(meta, enchantments);
            }
        }
        if (dynamicHead && meta instanceof SkullMeta skull) {
            GuiItems.applySkull(skull, rawHead, skullOwner, resolvers);
        }
        copy.setItemMeta(meta);
        return copy;
    }

    private static void appendExpandedLines(
            List<Component> target,
            String text,
            @Nullable CompiledPlaceholderTemplate precompiled,
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            TagResolver... resolvers
    ) {
        if (text.indexOf('\n') < 0) {
            if (precompiled != null) {
                target.add(GuiItems.mmWithCompiled(precompiled, owner, viewer, resolvers));
            } else {
                target.add(GuiItems.mmWithPlaceholders(owner, viewer, text, resolvers));
            }
            return;
        }
        String[] parts = text.split("\n", -1);
        for (String part : parts) {
            target.add(GuiItems.mmWithPlaceholders(owner, viewer, part, resolvers));
        }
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
            ItemStack custom = staticCustomMaterial != null ? CustomItemRegistry.build(staticCustomMaterial) : null;
            ItemStack stack = custom != null ? bakeOntoStack(custom.clone()) : bakeForMaterial(material);
            this.bakedPrototype = stack;
            return stack;
        }
    }

    private ItemStack bakeForMaterial(Material mat) {
        return bakeOntoStack(new ItemStack(mat, amount));
    }

    private ItemStack bakeOntoStack(ItemStack stack) {
        stack.setAmount(amount);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            if (staticName != null) {
                meta.displayName(staticName);
            }
            if (staticLore != null && !staticLore.isEmpty()) {
                meta.lore(staticLore);
            }
            if (sourceSpec.glintOverride() != null) {
                meta.setEnchantmentGlintOverride(sourceSpec.glintOverride());
            } else if (glow) {
                meta.setEnchantmentGlintOverride(true);
            }
            if (hideTooltip) {
                meta.setHideTooltip(true);
            }
            if (itemModel != null) {
                meta.setItemModel(itemModel);
            }
            GuiItems.applyModernComponents(meta, sourceSpec);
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
            if (!enchantments.isEmpty()) {
                GuiItems.applyEnchantments(meta, enchantments);
            }
            if (trimMaterial != null && trimPattern != null && meta instanceof ArmorMeta armorMeta) {
                GuiItems.applyArmorTrim(armorMeta, trimMaterial, trimPattern);
            }
            if (itemFlags.length > 0) {
                meta.addItemFlags(itemFlags);
            }
            stack.setItemMeta(meta);
        }
        return stack;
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

    private static @Nullable String extractSingleExpansionKey(String trimmed) {
        if (trimmed.length() > 2 && trimmed.startsWith("{") && trimmed.endsWith("}")) {
            String inner = trimmed.substring(1, trimmed.length() - 1).trim();
            if (!inner.isEmpty() && inner.indexOf('{') < 0 && inner.indexOf('}') < 0) {
                return GuiItems.normalizeTagKey(inner);
            }
        }
        return null;
    }

    private record CompiledLoreLine(
            @Nullable Component staticLine,
            @Nullable String dynamicTemplate,
            @Nullable CompiledPlaceholderTemplate compiledPlaceholders,
            @Nullable String expansionKey
    ) {
    }
}
