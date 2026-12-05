package com.aether.economy;

import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Optional;

@FunctionalInterface
public interface AetherPricingService {
    record PriceModifier(String id, String displayLangKey, double factor) {}
    record PriceQuote(long baseUnitPriceScaled, int quantity, long grossScaled, double channelTaxRate,
                      List<PriceModifier> modifiers, long netTotalScaled) {}
    record BatchItem(int slot, ItemStack stack, int quantity) {}
    record BatchLine(int slot, int quantity, long baseUnitPriceScaled, long netTotalScaled) {}
    record BatchQuote(List<BatchLine> lines, long grossScaled, long netTotalScaled, double channelTaxRate,
                      List<PriceModifier> modifiers) {
        public boolean isEmpty() { return lines.isEmpty() || netTotalScaled <= 0L; }
    }

    long baseUnitPriceScaled(ItemStack stack, @Nullable OfflinePlayer seller);

    default Optional<PriceQuote> quote(ItemStack stack, int quantity, @Nullable OfflinePlayer seller,
                                       double tax, List<PriceModifier> modifiers) {
        long base = baseUnitPriceScaled(stack, seller);
        if (base <= 0 || quantity <= 0 || !Double.isFinite(tax) || tax < 0 || tax > 1) return Optional.empty();
        try {
            long gross = Math.multiplyExact(base, quantity);
            BigDecimal net = BigDecimal.valueOf(gross).multiply(BigDecimal.ONE.subtract(BigDecimal.valueOf(tax)));
            for (PriceModifier modifier : modifiers) {
                if (!Double.isFinite(modifier.factor()) || modifier.factor() < 0) return Optional.empty();
                net = net.multiply(BigDecimal.valueOf(modifier.factor()));
            }
            return Optional.of(new PriceQuote(base, quantity, gross, tax, List.copyOf(modifiers),
                    net.setScale(0, RoundingMode.HALF_UP).longValueExact()));
        } catch (ArithmeticException overflow) {
            return Optional.empty();
        }
    }

    default BatchQuote quoteBatch(List<BatchItem> items, @Nullable OfflinePlayer seller,
                                  double tax, List<PriceModifier> modifiers) {
        if (items == null || items.isEmpty() || !Double.isFinite(tax) || tax < 0 || tax > 1) {
            return new BatchQuote(List.of(), 0L, 0L, tax, modifiers != null ? List.copyOf(modifiers) : List.of());
        }
        List<PriceModifier> safeMods = modifiers != null ? List.copyOf(modifiers) : List.of();
        BigDecimal factor = BigDecimal.ONE.subtract(BigDecimal.valueOf(tax));
        for (PriceModifier mod : safeMods) {
            if (!Double.isFinite(mod.factor()) || mod.factor() < 0) {
                return new BatchQuote(List.of(), 0L, 0L, tax, safeMods);
            }
            factor = factor.multiply(BigDecimal.valueOf(mod.factor()));
        }
        java.util.ArrayList<BatchLine> lines = new java.util.ArrayList<>(items.size());
        long totalGross = 0L;
        long totalNet = 0L;
        for (BatchItem item : items) {
            if (item == null || item.stack() == null || item.quantity() <= 0) continue;
            long base = baseUnitPriceScaled(item.stack(), seller);
            if (base <= 0L) continue;
            try {
                long gross = Math.multiplyExact(base, item.quantity());
                long lineNet = BigDecimal.valueOf(gross).multiply(factor)
                        .setScale(0, RoundingMode.HALF_UP).longValueExact();
                if (lineNet <= 0L) continue;
                totalGross = Math.addExact(totalGross, gross);
                totalNet = Math.addExact(totalNet, lineNet);
                lines.add(new BatchLine(item.slot(), item.quantity(), base, lineNet));
            } catch (ArithmeticException ignored) {
                break;
            }
        }
        return new BatchQuote(List.copyOf(lines), totalGross, totalNet, tax, safeMods);
    }
}
