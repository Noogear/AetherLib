package com.aether.economy.pricing;

import com.aether.economy.ledger.CurrencyId;
import com.aether.economy.ledger.TxChannel;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Dynamic marginal pricing SPI (ABI v3).
 *
 * <p>Decouples non-linear marginal quoting from payment routing so callers (ServerShop,
 * AetherChests, AetherMinions) can fire cancellable events, apply multipliers/taxes, route
 * funds through {@link com.aether.economy.ledger.EconomyLedgerService}, and then atomically
 * commit market volume via {@link #commitTrade(TradeCommit)}.
 */
public interface PricingEngineSPI {
    enum TradeSide { BUY, SELL }

    /**
     * Item to appraise. {@code prototype} should be a 1-item (or normal) stack while {@code quantity}
     * may represent arbitrary counts (even 100,000+ from StorageChests) without overflowing Paper's
     * stack-size component limit.
     */
    record MarginalItem(int slot, ItemStack prototype, int quantity) {
        public MarginalItem {
            Objects.requireNonNull(prototype, "prototype");
            if (quantity < 0) throw new IllegalArgumentException("Negative quantity: " + quantity);
        }
    }

    record MarginalLineQuote(
            int slot,
            String productOrPoolKey,
            CurrencyId currency,
            int acceptedQty,
            long grossMinor,
            long channelTaxMinor,
            long netMinor,
            @Nullable CurrencyId overflowCurrency,
            long overflowMinor
    ) {
        public MarginalLineQuote {
            Objects.requireNonNull(productOrPoolKey, "productOrPoolKey");
            Objects.requireNonNull(currency, "currency");
        }
    }

    record MarginalBatchQuote(
            UUID quoteId,
            TradeSide side,
            TxChannel channel,
            long capturedEpoch,
            List<MarginalLineQuote> lines,
            long totalNetMinor,
            Map<CurrencyId, Long> currencyTotals
    ) {
        public MarginalBatchQuote {
            Objects.requireNonNull(quoteId, "quoteId");
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(channel, "channel");
            lines = List.copyOf(lines);
            currencyTotals = Map.copyOf(currencyTotals);
        }

        public boolean isEmpty() {
            return lines.isEmpty() || (totalNetMinor <= 0L && currencyTotals.isEmpty());
        }
    }

    record CommittedLine(
            String productOrPoolKey,
            int quantity,
            long grossMinor,
            long netMinor,
            @Nullable CurrencyId overflowCurrency,
            long overflowMinor
    ) {
        public CommittedLine {
            Objects.requireNonNull(productOrPoolKey, "productOrPoolKey");
            if (quantity <= 0) throw new IllegalArgumentException("Committed quantity must be positive");
        }
    }

    record TradeCommit(
            UUID quoteId,
            TradeSide side,
            TxChannel channel,
            @Nullable UUID actorUuid,
            List<CommittedLine> lines
    ) {
        public TradeCommit {
            Objects.requireNonNull(quoteId, "quoteId");
            Objects.requireNonNull(side, "side");
            Objects.requireNonNull(channel, "channel");
            lines = List.copyOf(lines);
        }
    }

    /** Monotonically increasing epoch bumped whenever catalog, stock, or limits change. */
    long priceEpoch();

    /** Pure side-effect-free dynamic marginal quote for a batch of items. */
    MarginalBatchQuote quoteBatch(
            TradeSide side,
            TxChannel channel,
            @Nullable UUID actorUuid,
            List<MarginalItem> items
    );

    /** Commits actual traded volume back into dynamic liquidity pools, quotas, and OHLCV candles. */
    void commitTrade(TradeCommit commit);

    default Optional<MarginalLineQuote> quoteSingle(
            TradeSide side,
            TxChannel channel,
            @Nullable UUID actorUuid,
            ItemStack prototype,
            int quantity
    ) {
        if (prototype == null || quantity <= 0) {
            return Optional.empty();
        }
        MarginalBatchQuote batch = quoteBatch(side, channel, actorUuid, List.of(new MarginalItem(0, prototype, quantity)));
        return batch.lines().isEmpty() ? Optional.empty() : Optional.of(batch.lines().getFirst());
    }
}
