package com.aether.economy;

import com.aether.economy.ledger.AccountId;
import com.aether.economy.ledger.AnchorLocation;
import com.aether.economy.ledger.CurrencyId;
import com.aether.economy.ledger.CurrencySpec;
import com.aether.economy.ledger.EconomyError;
import com.aether.economy.ledger.EconomyLedgerService;
import com.aether.economy.ledger.ExpenseRequest;
import com.aether.economy.ledger.FundingPolicy;
import com.aether.economy.ledger.IncomeBatchReceipt;
import com.aether.economy.ledger.IncomeRequest;
import com.aether.economy.ledger.IncomeRoutingPolicyProvider;
import com.aether.economy.ledger.LedgerLeg;
import com.aether.economy.ledger.MultiLegTransfer;
import com.aether.economy.ledger.RoutingPlan;
import com.aether.economy.ledger.TransferReceipt;
import com.aether.economy.ledger.TxChannel;
import com.aether.economy.pricing.PricingEngineSPI;
import com.aether.economy.pricing.PricingEngineSPI.CommittedLine;
import com.aether.economy.pricing.PricingEngineSPI.TradeCommit;
import com.aether.economy.pricing.PricingEngineSPI.TradeSide;
import com.aether.runtime.hub.AetherServices;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Shared ACID ledger operations unifying single/multi-currency transfers, routed expenses with
 * multi-leg rollbacks, and machine auto-sell batch settlements across AetherLib and business plugins.
 */
public final class LedgerOps {

    private static final AetherServices.ServiceRef<EconomyLedgerService> LEDGER_REF =
            AetherServices.watch(EconomyLedgerService.class);
    private static final AetherServices.ServiceRef<PricingEngineSPI> PRICING_REF =
            AetherServices.watch(PricingEngineSPI.class);

    public record CurrencyAmount(@Nullable String currencyKey, BigDecimal amount) {
        public static CurrencyAmount parse(String raw) {
            String trimmed = raw == null ? "" : raw.trim();
            if (trimmed.isEmpty()) throw new IllegalArgumentException("Missing currency amount");
            String[] parts = trimmed.split("\\s+");
            if (parts.length == 1) {
                return new CurrencyAmount(null, new BigDecimal(parts[0]));
            }
            if (parts.length == 2) {
                return new CurrencyAmount(parts[0], new BigDecimal(parts[1]));
            }
            throw new IllegalArgumentException("Expected [currency] <amount>: " + raw);
        }
    }

    public enum TransferOutcome {
        OK,
        ECONOMY_UNAVAILABLE,
        UNKNOWN_CURRENCY,
        ZERO,
        FAILED
    }

    private LedgerOps() {
    }

    public static @Nullable EconomyLedgerService resolveLedger(@Nullable Plugin host) {
        EconomyLedgerService watched = LEDGER_REF.get();
        if (watched != null) return watched;
        return host != null
                ? AetherServices.find(host, EconomyLedgerService.class)
                : AetherServices.find(EconomyLedgerService.class);
    }

    public static @Nullable PricingEngineSPI resolvePricing() {
        PricingEngineSPI watched = PRICING_REF.get();
        return watched != null ? watched : AetherServices.find(PricingEngineSPI.class);
    }

    public static long pricingEpoch(long localEpoch, long customItemEpoch) {
        PricingEngineSPI prices = resolvePricing();
        return localEpoch + customItemEpoch + (prices != null ? prices.priceEpoch() : 0L);
    }

    public static @Nullable CurrencySpec resolveCurrency(
            EconomyLedgerService ledger,
            @Nullable String currencyKey
    ) {
        if (currencyKey == null || currencyKey.isBlank()) {
            return ledger.currencies().primary();
        }
        return ledger.currencies().find(currencyKey.trim()).orElse(null);
    }

    public static @Nullable Map<CurrencySpec, Long> aggregatePositive(
            EconomyLedgerService ledger,
            List<CurrencyAmount> checks
    ) {
        var totals = new LinkedHashMap<CurrencySpec, Long>();
        for (CurrencyAmount check : checks) {
            CurrencySpec spec = resolveCurrency(ledger, check.currencyKey());
            if (spec == null) return null;
            long minor;
            try {
                minor = check.amount().movePointRight(spec.scale()).longValueExact();
            } catch (ArithmeticException overflow) {
                return null;
            }
            if (minor <= 0L) return null;
            try {
                totals.merge(spec, minor, Math::addExact);
            } catch (ArithmeticException overflow) {
                return null;
            }
        }
        return totals;
    }

    public static boolean hasBalance(
            @Nullable Plugin host,
            UUID playerId,
            CurrencyAmount req
    ) {
        EconomyLedgerService ledger = resolveLedger(host);
        if (ledger == null || playerId == null || req == null) return false;
        CurrencySpec currency = resolveCurrency(ledger, req.currencyKey());
        if (currency == null) return false;
        long required;
        try {
            required = req.amount().movePointRight(currency.scale()).longValueExact();
        } catch (ArithmeticException overflow) {
            return false;
        }
        return ledger.balanceMinor(AccountId.player(playerId), currency.id()) >= required;
    }

    public static boolean hasAllBalances(
            @Nullable Plugin host,
            UUID playerId,
            List<CurrencyAmount> checks
    ) {
        if (checks == null || checks.isEmpty()) return true;
        EconomyLedgerService ledger = resolveLedger(host);
        if (ledger == null || playerId == null) return false;
        var totals = aggregatePositive(ledger, checks);
        if (totals == null) return false;
        AccountId account = AccountId.player(playerId);
        for (var entry : totals.entrySet()) {
            if (ledger.balanceMinor(account, entry.getKey().id()) < entry.getValue()) {
                return false;
            }
        }
        return true;
    }

    public static TransferOutcome transferPlayer(
            @Nullable Plugin host,
            UUID playerId,
            CurrencyAmount req,
            @Nullable UUID txId,
            String sourcePlugin,
            String counterpartyNamespace,
            String note
    ) {
        EconomyLedgerService ledger = resolveLedger(host);
        if (ledger == null || playerId == null) return TransferOutcome.ECONOMY_UNAVAILABLE;
        CurrencySpec currency = resolveCurrency(ledger, req.currencyKey());
        if (currency == null) return TransferOutcome.UNKNOWN_CURRENCY;
        long delta;
        try {
            delta = req.amount().movePointRight(currency.scale()).longValueExact();
        } catch (ArithmeticException overflow) {
            return TransferOutcome.FAILED;
        }
        if (delta == 0L) return TransferOutcome.ZERO;
        AccountId counterparty = delta > 0L
                ? AccountId.systemMint(counterpartyNamespace)
                : AccountId.taxSink(counterpartyNamespace);
        TransferReceipt receipt = ledger.executeAtomic(new MultiLegTransfer(
                txId == null ? UUID.randomUUID() : txId,
                TxChannel.ADMIN,
                Objects.requireNonNullElse(sourcePlugin, "AetherLib"),
                playerId,
                List.of(
                        new LedgerLeg(AccountId.player(playerId), currency.id(), delta, delta < 0L, currency.maxBalanceMinor()),
                        new LedgerLeg(counterparty, currency.id(), Math.negateExact(delta), false, Long.MAX_VALUE)
                ),
                false,
                note
        ));
        return receipt.success() ? TransferOutcome.OK : TransferOutcome.FAILED;
    }

    public static boolean deductBatch(
            @Nullable Plugin host,
            UUID playerId,
            List<CurrencyAmount> checks,
            UUID txId,
            String sourcePlugin,
            @Nullable String sinkNamespace,
            String note
    ) {
        if (checks == null || checks.isEmpty()) return true;
        EconomyLedgerService ledger = resolveLedger(host);
        if (ledger == null || playerId == null) return false;
        var totals = aggregatePositive(ledger, checks);
        if (totals == null || totals.isEmpty()) return false;
        AccountId playerAccount = AccountId.player(playerId);
        AccountId sink = AccountId.taxSink(
                sinkNamespace == null || sinkNamespace.isBlank() ? "aether-advancement" : sinkNamespace);
        var legs = new ArrayList<LedgerLeg>(totals.size() * 2);
        for (var entry : totals.entrySet()) {
            CurrencySpec spec = entry.getKey();
            long minor = entry.getValue();
            legs.add(new LedgerLeg(playerAccount, spec.id(), -minor, true, spec.maxBalanceMinor()));
            legs.add(new LedgerLeg(sink, spec.id(), minor, false, Long.MAX_VALUE));
        }
        TransferReceipt receipt = ledger.executeAtomic(new MultiLegTransfer(
                txId,
                TxChannel.ADMIN,
                Objects.requireNonNullElse(sourcePlugin, "AetherLib"),
                playerId,
                legs,
                false,
                note
        ));
        return receipt.success();
    }

    /**
     * Builds an atomic multi-leg refund returning minor units to an optional island treasury
     * and/or player wallet. Returns {@code null} when total refund is non-positive.
     */
    public static @Nullable MultiLegTransfer buildRefundTransfer(
            CurrencyId currency,
            @Nullable UUID actorId,
            @Nullable UUID islandId,
            long treasuryRefundMinor,
            @Nullable UUID walletPlayerId,
            long walletRefundMinor,
            String sourcePlugin,
            String mintNamespace,
            String note
    ) {
        long bank = (treasuryRefundMinor > 0L && islandId != null) ? treasuryRefundMinor : 0L;
        long wallet = (walletRefundMinor > 0L && walletPlayerId != null) ? walletRefundMinor : 0L;
        long total;
        try {
            total = Math.addExact(bank, wallet);
        } catch (ArithmeticException overflow) {
            total = Long.MAX_VALUE;
        }
        if (total <= 0L) {
            return null;
        }
        List<LedgerLeg> legs = new ArrayList<>(3);
        legs.add(new LedgerLeg(AccountId.systemMint(mintNamespace), currency, -total, false, Long.MAX_VALUE));
        if (bank > 0L) {
            legs.add(new LedgerLeg(AccountId.island(islandId), currency, bank, false, Long.MAX_VALUE));
        }
        if (wallet > 0L) {
            legs.add(new LedgerLeg(AccountId.player(walletPlayerId), currency, wallet, false, Long.MAX_VALUE));
        }
        return new MultiLegTransfer(
                UUID.randomUUID(), TxChannel.REFUND, sourcePlugin, actorId, legs, false, note
        );
    }

    /**
     * Submits a routed expense with durable WAL confirmation and returns a ready-to-invoke atomic
     * multi-leg rollback supplier (or {@code null} if planning/charging failed).
     */
    public static CompletableFuture<@Nullable Supplier<CompletableFuture<Boolean>>> submitRoutedExpenseWithRollback(
            EconomyLedgerService ledger,
            ExpenseRequest req,
            String refundMintNamespace,
            String refundNote
    ) {
        CurrencySpec currency = ledger.currencies().require(req.currency());
        UUID payer = req.ownerId();
        UUID actor = req.actorId() != null ? req.actorId() : payer;
        IncomeRoutingPolicyProvider policy = ledger.routingPolicy();

        List<LedgerLeg> chargeLegs;
        MultiLegTransfer refund;
        Runnable onCommitted;

        if (policy != null) {
            RoutingPlan plan = policy.planExpense(req, ledger);
            if (!plan.allowed()) {
                return CompletableFuture.completedFuture(null);
            }
            chargeLegs = plan.legs();
            onCommitted = plan.onCommitted();
            refund = buildRefundTransfer(
                    currency.id(), actor,
                    plan.islandId(), -plan.treasuryDeltaMinor(),
                    payer, -plan.walletDeltaMinor(),
                    req.sourcePlugin(), refundMintNamespace, refundNote
            );
        } else {
            if (req.fundingPolicy() == FundingPolicy.TREASURY_ONLY) {
                return CompletableFuture.completedFuture(null);
            }
            chargeLegs = List.of(
                    new LedgerLeg(AccountId.player(payer), currency.id(), -req.amountMinor(), true, currency.maxBalanceMinor()),
                    new LedgerLeg(req.destination(), currency.id(), req.amountMinor(), false, Long.MAX_VALUE)
            );
            refund = buildRefundTransfer(
                    currency.id(), actor, null, 0L, payer, req.amountMinor(),
                    req.sourcePlugin(), refundMintNamespace, refundNote
            );
            onCommitted = null;
        }

        MultiLegTransfer charge = new MultiLegTransfer(
                req.txId(), req.channel(), req.sourcePlugin(), actor, chargeLegs, req.coalesceAuditLog(), req.note()
        );
        return ledger.submit(charge).<@Nullable Supplier<CompletableFuture<Boolean>>>thenApply(receipt -> {
            if (!receipt.success()) {
                return null;
            }
            if (onCommitted != null) {
                onCommitted.run();
            }
            if (refund == null) {
                return () -> CompletableFuture.completedFuture(true);
            }
            return () -> ledger.submit(refund).thenApply(TransferReceipt::success).toCompletableFuture();
        }).toCompletableFuture();
    }

    /**
     * Routes a multi-currency machine sale batch atomically via {@link EconomyLedgerService#routeIncomeBatch(List)}
     * and commits accepted volume to {@link PricingEngineSPI} on success.
     */
    public static IncomeBatchReceipt settleSaleBatch(
            EconomyLedgerService ledger,
            @Nullable PricingEngineSPI prices,
            @Nullable UUID quoteId,
            TxChannel channel,
            String sourcePlugin,
            UUID ownerId,
            @Nullable AnchorLocation anchor,
            Map<CurrencyId, Long> payouts,
            List<CommittedLine> committedLines,
            String mintNamespace,
            String note
    ) {
        UUID saleId = UUID.randomUUID();
        List<IncomeRequest> requests = new ArrayList<>(payouts.size());
        AccountId mint = AccountId.systemMint(mintNamespace);
        payouts.forEach((currency, amount) -> requests.add(new IncomeRequest(
                saleId, channel, sourcePlugin, currency, ownerId, ownerId, null,
                anchor, amount, mint, true, note)));
        IncomeBatchReceipt settlement = ledger.routeIncomeBatch(requests);
        if (settlement.receipt().success() && prices != null && quoteId != null && !committedLines.isEmpty()) {
            try {
                prices.commitTrade(new TradeCommit(quoteId, TradeSide.SELL, channel, ownerId, committedLines));
            } catch (RuntimeException failure) {
                System.getLogger(LedgerOps.class.getName()).log(System.Logger.Level.ERROR,
                        "Market update failed after payment " + saleId, failure);
            }
        }
        return settlement;
    }

    /** Unified machine-facing status string mapping for {@link EconomyError} (null for generic errors). */
    public static @Nullable String mapMachineStatus(@Nullable EconomyError error) {
        if (error == null) return null;
        return switch (error) {
            case CAPACITY -> "bank-cap-reached";
            case NO_PERMISSION -> "machine-no-access";
            default -> null;
        };
    }

    /** Unified non-null machine-facing error code mapping for {@link EconomyError}. */
    public static String mapMachineError(@Nullable EconomyError error) {
        if (error == null) return "economy-unavailable";
        String status = mapMachineStatus(error);
        return status != null ? status : error.name().toLowerCase(java.util.Locale.ROOT);
    }
}
