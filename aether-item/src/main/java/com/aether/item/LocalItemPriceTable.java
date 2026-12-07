package com.aether.item;

import com.aether.runtime.PaperMaterials;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.node.SourceSpan;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

public final class LocalItemPriceTable {
    private static final Pattern CUSTOM_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+(?::[a-z0-9_./-]+)*",
            Pattern.CASE_INSENSITIVE);
    public static final LocalItemPriceTable EMPTY = new LocalItemPriceTable(Map.of(), Map.of(), Map.of());

    private final Map<Material, BigDecimal> vanillaPrices;
    private final Map<Material, Double> vanillaDoubles;
    private final Map<String, BigDecimal> rawCustomPrices;
    private final Map<String, BigDecimal> rawPrices;
    private volatile CustomPrices custom;

    private LocalItemPriceTable(Map<Material, BigDecimal> vanilla, Map<String, BigDecimal> rawCustom,
                                Map<String, BigDecimal> raw) {
        vanillaPrices = Collections.unmodifiableMap(vanilla);
        Map<Material, Double> doubles = new EnumMap<>(Material.class);
        vanilla.forEach((material, value) -> doubles.put(material, value.doubleValue()));
        vanillaDoubles = Collections.unmodifiableMap(doubles);
        rawCustomPrices = Collections.unmodifiableMap(rawCustom);
        rawPrices = Collections.unmodifiableMap(raw);
    }

    public static LocalItemPriceTable compile(Map<String, BigDecimal> prices, @Nullable ConfigDiagnostics diagnostics,
                                              @Nullable String sourceName) {
        return compile(prices, diagnostics, sourceName, false);
    }

    public static LocalItemPriceTable compileScaled(Map<Material, Long> vanillaPrices, Map<String, Long> customPrices) {
        Map<String, BigDecimal> prices = new LinkedHashMap<>();
        vanillaPrices.forEach((material, amount) -> prices.put(material.name(), BigDecimal.valueOf(amount)));
        customPrices.forEach((key, amount) -> {
            if (isCustomId(key.trim())) {
                prices.put(key, BigDecimal.valueOf(amount));
            }
        });
        return compile(prices, null, null, true);
    }

    private static LocalItemPriceTable compile(Map<String, BigDecimal> prices, @Nullable ConfigDiagnostics diagnostics,
                                               @Nullable String sourceName, boolean includeZero) {
        Map<Material, BigDecimal> vanilla = new EnumMap<>(Material.class);
        Map<String, BigDecimal> custom = new LinkedHashMap<>();
        Map<String, BigDecimal> raw = new LinkedHashMap<>();
        prices.forEach((key, value) -> {
            if (value == null || (value.signum() < 0 || (!includeZero && value.signum() == 0))) {
                return;
            }
            if (key != null && isCustomId(key.trim())) {
                custom.put(key.trim(), value);
                raw.put(key.trim(), value);
            } else {
                Material material = key == null ? null : PaperMaterials.find(key.trim().toLowerCase(Locale.ROOT));
                if (material != null && !ItemComponents.isAir(material)) {
                    vanilla.put(material, value);
                    raw.put(material.name(), value);
                } else if (diagnostics != null) {
                    diagnostics.warn(DiagnosticCategory.VALIDATION, SourceSpan.ofSource(sourceName == null ? "" : sourceName),
                            "prices." + key, "Invalid item price key '" + key + "'");
                }
            }
        });
        return raw.isEmpty() ? EMPTY : new LocalItemPriceTable(vanilla, custom, raw);
    }

    public static LocalItemPriceTable compileDoubles(Map<String, Double> prices, @Nullable ConfigDiagnostics diagnostics,
                                                     @Nullable String sourceName) {
        Map<String, BigDecimal> decimals = new LinkedHashMap<>();
        prices.forEach((key, amount) -> {
            if (amount != null && Double.isFinite(amount)) {
                decimals.put(key, BigDecimal.valueOf(amount));
            }
        });
        return compile(decimals, diagnostics, sourceName);
    }

    static boolean isCustomId(String key) {
        return !key.regionMatches(true, 0, "minecraft:", 0, 10) && CUSTOM_ID.matcher(key).matches();
    }

    public @Nullable BigDecimal unitPrice(@Nullable ItemStack stack) {
        if (stack == null || ItemComponents.isAir(stack.getType())) {
            return null;
        }
        var prices = custom();
        String id = prices.namespaces().isEmpty() ? null : CustomItemRegistry.identify(stack, prices.namespaces());
        BigDecimal price = id == null ? null : prices.decimals().get(id);
        return price == null ? unitPrice(stack.getType()) : price;
    }

    public @Nullable BigDecimal unitPrice(@Nullable Material material) {
        return material == null ? null : vanillaPrices.get(material);
    }

    public double unitPriceDouble(@Nullable ItemStack stack) {
        if (stack == null || ItemComponents.isAir(stack.getType())) {
            return 0.0;
        }
        var prices = custom();
        String id = prices.namespaces().isEmpty() ? null : CustomItemRegistry.identify(stack, prices.namespaces());
        Double price = id == null ? null : prices.doubles().get(id);
        return price == null ? unitPriceDouble(stack.getType()) : price;
    }

    public double unitPriceDouble(@Nullable Material material) {
        Double price = material == null ? null : vanillaDoubles.get(material);
        return price == null ? 0.0 : price;
    }

    public Map<Material, BigDecimal> vanillaPrices() {
        return vanillaPrices;
    }

    public Map<Material, Double> vanillaDoubles() {
        return vanillaDoubles;
    }

    public Map<String, BigDecimal> customPrices() {
        return custom().decimals();
    }

    Map<String, BigDecimal> rawPrices() {
        return rawPrices;
    }

    public boolean isEmpty() {
        return rawPrices.isEmpty();
    }

    private CustomPrices custom() {
        long epoch = CustomItemRegistry.epoch();
        CustomPrices compiled = custom;
        if (compiled != null && compiled.epoch() == epoch) {
            return compiled;
        }
        synchronized (this) {
            epoch = CustomItemRegistry.epoch();
            if (custom == null || custom.epoch() != epoch) {
                Map<String, BigDecimal> decimals = new LinkedHashMap<>();
                rawCustomPrices.forEach((id, amount) -> decimals.put(CustomItemRegistry.normalizeId(id), amount));
                Map<String, Double> doubles = new LinkedHashMap<>();
                decimals.forEach((id, amount) -> doubles.put(id, amount.doubleValue()));
                custom = new CustomPrices(epoch, Map.copyOf(decimals), Map.copyOf(doubles),
                        CustomItemRegistry.namespaces(decimals.keySet()));
            }
            return custom;
        }
    }

    private record CustomPrices(long epoch, Map<String, BigDecimal> decimals, Map<String, Double> doubles, java.util.Set<String> namespaces) {
    }
}
