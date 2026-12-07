package com.aether.item;

import com.aether.text.AetherText;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

/**
 * Startup-compiled item blueprint eliminating runtime {@link Material#matchMaterial},
 * {@link NamespacedKey#fromString}, hex color parsing, item flag parsing, and static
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
    private final @Nullable Color color;
    private final List<String> itemFlags;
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

    private volatile @Nullable Prototype bakedPrototype;
    private static final int MAX_LOCALIZED_CACHE = 32;
    private final Cache<Locale, LocalizedTemplate> localizedCache =
            Caffeine.newBuilder().maximumSize(MAX_LOCALIZED_CACHE).build();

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
            @Nullable Color color,
            List<String> itemFlags,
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

        List<String> flagList = GuiItems.normalizedFlags(spec.itemFlags());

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
                spec.glow(), spec.hideTooltip(), modelKey,
                parsedColor, flagList, spec.enchantments(), spec.trimMaterial(), spec.trimPattern(),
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
        localizedCache.invalidateAll();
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
        LocalizedTemplate localized = localizedCache.get(locale, loc -> compileLocalized(loc, langExpander));
        return renderWithLocalized(localized, prototype, appendLore, skullOwner, viewer, multiLineLore, langExpander, null, resolvers);
    }

    public @Nullable ExternalSnapshot evaluateExternalSnapshot(@Nullable OfflinePlayer owner, Player viewer,
                                                                @Nullable Locale locale,
                                                                @Nullable UnaryOperator<String> langExpander) {
        if (locale == null || langExpander == null || dynamicHead) {
            return null;
        }
        LocalizedTemplate localized = localizedCache.get(locale, loc -> compileLocalized(loc, langExpander));
        if (!localized.snapshotEligible) {
            return null;
        }
        var backend = GuiItems.externalPlaceholderBackend();
        String[][] values = new String[2 + localized.loreLines.size()][];
        values[0] = tokenValues(localized.compiledMaterial, backend, owner, viewer);
        values[1] = tokenValues(localized.compiledName, backend, owner, viewer);
        for (int i = 0; i < localized.loreLines.size(); i++) {
            values[i + 2] = tokenValues(localized.loreLines.get(i).compiledPlaceholders, backend, owner, viewer);
        }
        return new ExternalSnapshot(localized, values, prototypeEpoch(), backend);
    }

    private static @Nullable String[] tokenValues(@Nullable CompiledPlaceholderTemplate template,
                                                   @Nullable com.aether.text.placeholder.ExternalPlaceholderBackend backend,
                                                   @Nullable OfflinePlayer owner, Player viewer) {
        return template == null ? null : template.evaluateTokenValues(backend, owner, viewer);
    }

    public ItemStack renderFromSnapshot(ExternalSnapshot snapshot, @Nullable OfflinePlayer owner, Player viewer,
                                        UnaryOperator<String> langExpander, TagResolver... resolvers) {
        return renderWithLocalized(snapshot.localized, null, false, owner, viewer, null, langExpander,
                snapshot.values, resolvers);
    }

    public static final class ExternalSnapshot {
        private final LocalizedTemplate localized;
        private final String[][] values;
        private final long epoch;
        private final @Nullable com.aether.text.placeholder.ExternalPlaceholderBackend backend;

        private ExternalSnapshot(LocalizedTemplate localized, String[][] values, long epoch,
                                 @Nullable com.aether.text.placeholder.ExternalPlaceholderBackend backend) {
            this.localized = localized;
            this.values = values;
            this.epoch = epoch;
            this.backend = backend;
        }

        public boolean sameValues(ExternalSnapshot other) {
            return localized == other.localized && epoch == other.epoch && backend == other.backend
                    && java.util.Arrays.deepEquals(values, other.values);
        }
    }

    LocalizedTemplate compileLocalized(@Nullable Locale locale, UnaryOperator<String> langExpander) {
        String locMat = dynamicMaterialTemplate != null ? langExpander.apply(dynamicMaterialTemplate) : null;
        CompiledPlaceholderTemplate locMatCompiled = locMat != null ? CompiledPlaceholderTemplate.compile(locMat) : null;

        Component locStaticName = staticName;
        String locDynName = null;
        CompiledPlaceholderTemplate locNameCompiled = null;
        if (dynamicNameTemplate != null) {
            String expanded = langExpander.apply(dynamicNameTemplate);
            String normalized = GuiItems.normalizePlaceholders(expanded);
            if (!GuiItems.containsDynamicToken(expanded) && !GuiItems.containsDynamicToken(normalized)) {
                locStaticName = AetherText.renderNoItalic(locale, normalized);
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
                        if (!GuiItems.containsDynamicToken(part) && !GuiItems.containsDynamicToken(norm)) {
                            locLines.add(new CompiledLoreLine(AetherText.renderNoItalic(locale, norm), null, null, null));
                        } else {
                            allStatic = false;
                            locLines.add(new CompiledLoreLine(null, norm, CompiledPlaceholderTemplate.compile(norm), null));
                        }
                    }
                } else {
                    String norm = GuiItems.normalizePlaceholders(expanded);
                    if (!GuiItems.containsDynamicToken(expanded) && !GuiItems.containsDynamicToken(norm)) {
                        locLines.add(new CompiledLoreLine(AetherText.renderNoItalic(locale, norm), null, null, null));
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
            @Nullable String[][] values,
            TagResolver... resolvers
    ) {
        boolean hasMultiLine = multiLineLore != null && !multiLineLore.isEmpty();
        boolean usePrototype = prototype != null && !prototype.getType().isAir() && !hasExplicitMaterial;
        if (!usePrototype && loc.fullyStatic && !hasMultiLine) {
            long epoch = prototypeEpoch();
            Prototype cached = loc.bakedPrototype;
            if (cached == null || cached.epoch() != epoch) {
                synchronized (loc) {
                    cached = loc.bakedPrototype;
                    if (cached == null || cached.epoch() != epoch) {
                        cached = new Prototype(epoch, bakeLocalizedPrototype(loc));
                        loc.bakedPrototype = cached;
                    }
                }
            }
            return cached.item();
        }
        ItemStack copy;
        if (usePrototype) {
            copy = prototype.clone();
        } else if (loc.dynamicMaterial != null) {
            String matExpr = loc.dynamicMaterial;
            if (loc.compiledMaterial != null && !loc.compiledMaterial.isStatic()) {
                matExpr = values == null
                        ? loc.compiledMaterial.evaluatePlain(GuiItems.externalPlaceholderBackend(), skullOwner, viewer)
                        : loc.compiledMaterial.plainFromValues(values[0]);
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
        if (copy.getType().isAir()) {
            return copy;
        }
        if (loc.dynamicName != null && loc.compiledName != null) {
            ItemComponents.setCustomName(copy, values == null
                    ? GuiItems.mmWithCompiled(loc.compiledName, skullOwner, viewer, resolvers)
                    : GuiItems.mmWithSnapshot(loc.compiledName, values[1], skullOwner, viewer, resolvers));
        } else if (loc.staticName != null) {
            ItemComponents.setCustomName(copy, loc.staticName);
        }
        if (!loc.loreLines.isEmpty()) {
            if (!usePrototype && loc.staticLore != null && !hasMultiLine) {
                ItemComponents.setLore(copy, loc.staticLore);
            } else {
                List<Component> renderedLore = new ArrayList<>(loc.loreLines.size() + 4);
                if (usePrototype && appendLore) {
                    renderedLore.addAll(ItemComponents.lore(copy));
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
                        renderedLore.add(values == null
                                ? GuiItems.mmWithCompiled(line.compiledPlaceholders, skullOwner, viewer, resolvers)
                                : GuiItems.mmWithSnapshot(line.compiledPlaceholders, values[i + 2], skullOwner, viewer, resolvers));
                    }
                }
                ItemComponents.setLore(copy, renderedLore);
            }
        }
        if (usePrototype) {
            if (sourceSpec.glintOverride() != null) {
                ItemComponents.setGlintOverride(copy, sourceSpec.glintOverride());
            } else if (glow) {
                ItemComponents.setGlintOverride(copy, true);
            }
            GuiItems.applyModernComponents(copy, sourceSpec);
            if (!enchantments.isEmpty()) {
                GuiItems.applyEnchantments(copy, enchantments);
            }
            ItemComponents.applyTooltip(copy, hideTooltip, itemFlags);
        }
        if (dynamicHead) {
            GuiItems.applySkull(copy, rawHead, skullOwner, resolvers);
        }
        return copy;
    }

    private ItemStack bakeLocalizedPrototype(LocalizedTemplate loc) {
        ItemStack stack = getOrBakePrototype().clone();
        if (!stack.getType().isAir()) {
            if (loc.staticName != null) {
                ItemComponents.setCustomName(stack, loc.staticName);
            }
            if (loc.staticLore != null && !loc.staticLore.isEmpty()) {
                ItemComponents.setLore(stack, loc.staticLore);
            }
        }
        return stack;
    }

    static final class LocalizedTemplate {
        final @Nullable String dynamicMaterial;
        final @Nullable CompiledPlaceholderTemplate compiledMaterial;
        final @Nullable Component staticName;
        final @Nullable String dynamicName;
        final @Nullable CompiledPlaceholderTemplate compiledName;
        final @Nullable List<Component> staticLore;
        final List<CompiledLoreLine> loreLines;
        final boolean fullyStatic;
        final boolean snapshotEligible;
        volatile @Nullable Prototype bakedPrototype;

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
            this.snapshotEligible = !fullyStatic && externallyDriven(compiledMaterial) && externallyDriven(compiledName)
                    && loreLines.stream().allMatch(line -> line.expansionKey == null && externallyDriven(line.compiledPlaceholders));
        }

        private static boolean externallyDriven(@Nullable CompiledPlaceholderTemplate template) {
            return template == null || template.raw().indexOf('{') < 0
                    && !GuiItems.containsUnresolvedMiniMessageTag(template.raw());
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
        if (copy.getType().isAir()) {
            return copy;
        }
        if (dynamicNameTemplate != null) {
            String expanded = textPreprocessor != null ? textPreprocessor.apply(dynamicNameTemplate) : dynamicNameTemplate;
            if (expanded.equals(dynamicNameTemplate) && compiledNamePlaceholders != null) {
                ItemComponents.setCustomName(copy, GuiItems.mmWithCompiled(compiledNamePlaceholders, skullOwner, viewer, resolvers));
            } else {
                ItemComponents.setCustomName(copy, GuiItems.mmWithPlaceholders(skullOwner, viewer, expanded, resolvers));
            }
        } else if (usePrototype && staticName != null) {
            ItemComponents.setCustomName(copy, staticName);
        }
        if (!loreLines.isEmpty() && (usePrototype || staticLore == null || hasMultiLine)) {
            List<Component> renderedLore = new ArrayList<>(loreLines.size() + 4);
            if (usePrototype && appendLore) {
                renderedLore.addAll(ItemComponents.lore(copy));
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
            ItemComponents.setLore(copy, renderedLore);
        }
        if (usePrototype) {
            if (sourceSpec.glintOverride() != null) {
                ItemComponents.setGlintOverride(copy, sourceSpec.glintOverride());
            } else if (glow) {
                ItemComponents.setGlintOverride(copy, true);
            }
            GuiItems.applyModernComponents(copy, sourceSpec);
            if (!enchantments.isEmpty()) {
                GuiItems.applyEnchantments(copy, enchantments);
            }
            ItemComponents.applyTooltip(copy, hideTooltip, itemFlags);
        }
        if (dynamicHead) {
            GuiItems.applySkull(copy, rawHead, skullOwner, resolvers);
        }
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

    private record Prototype(long epoch, ItemStack item) {}

    private long prototypeEpoch() {
        return staticCustomMaterial == null ? 0L : CustomItemRegistry.epoch();
    }

    private ItemStack getOrBakePrototype() {
        long epoch = prototypeEpoch();
        Prototype cached = bakedPrototype;
        if (cached != null && cached.epoch() == epoch) {
            return cached.item();
        }
        synchronized (this) {
            cached = bakedPrototype;
            if (cached == null || cached.epoch() != epoch) {
                ItemStack custom = staticCustomMaterial != null ? CustomItemRegistry.build(staticCustomMaterial) : null;
                ItemStack stack = custom != null ? bakeOntoStack(custom.clone()) : bakeForMaterial(material);
                cached = new Prototype(epoch, stack);
                bakedPrototype = cached;
            }
            return cached.item();
        }
    }

    private ItemStack bakeForMaterial(Material mat) {
        return bakeOntoStack(ItemComponents.createStack(mat, amount));
    }

    private ItemStack bakeOntoStack(ItemStack stack) {
        stack.setAmount(amount);
        if (stack.getType().isAir()) {
            return stack;
        }
        if (staticName != null) {
            ItemComponents.setCustomName(stack, staticName);
        }
        if (staticLore != null && !staticLore.isEmpty()) {
            ItemComponents.setLore(stack, staticLore);
        }
        if (sourceSpec.glintOverride() != null) {
            ItemComponents.setGlintOverride(stack, sourceSpec.glintOverride());
        } else if (glow) {
            ItemComponents.setGlintOverride(stack, true);
        }
        if (itemModel != null) {
            ItemComponents.setItemModel(stack, itemModel);
        }
        GuiItems.applyModernComponents(stack, sourceSpec);
        if (color != null) {
            GuiItems.applyColor(stack, color);
        }
        if (!dynamicHead && rawHead != null) {
            GuiItems.applySkull(stack, rawHead, null);
        }
        GuiItems.applyEnchantments(stack, enchantments);
        GuiItems.applyArmorTrim(stack, trimMaterial, trimPattern);
        ItemComponents.applyTooltip(stack, hideTooltip, itemFlags);
        return stack;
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

    record CompiledLoreLine(
            @Nullable Component staticLine,
            @Nullable String dynamicTemplate,
            @Nullable CompiledPlaceholderTemplate compiledPlaceholders,
            @Nullable String expansionKey
    ) {
    }
}
