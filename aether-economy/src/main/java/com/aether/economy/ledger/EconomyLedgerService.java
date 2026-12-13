package com.aether.economy.ledger;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/**
 * Single-JVM high-throughput multi-currency ACID ledger SPI (ABI v3).
 *
 * <p>{@link #executeAtomic(MultiLegTransfer)} commits immediately into the striped-lock hot memory
 * ledger (&lt;50 us, zero tick-thread disk blocking) and enqueues durable persistence onto the
 * async SQLite WAL Group-Commit writer. Callers requiring post-fsync confirmation may await
 * {@link #submit(MultiLegTransfer)}.
 */
public interface EconomyLedgerService {
    int ABI_VERSION = 3;

    CurrencyRegistry currencies();

    /** O(1) lock-free memory read (with bounded LRU fallback for cold offline accounts). */
    long balanceMinor(AccountId account, CurrencyId currency);

    /**
     * Executes a multi-leg transfer atomically against the hot memory ledger without blocking
     * on disk fsync, while enqueueing durable WAL persistence.
     */
    TransferReceipt executeAtomic(MultiLegTransfer transfer);

    /** Executes atomically and completes the returned future after durable WAL commit. */
    CompletionStage<TransferReceipt> submit(MultiLegTransfer transfer);

    /** Runs a short SQL operation on the writer thread atomically alongside ledger transfers. */
    <T> CompletionStage<T> transact(LedgerWork<T> work);

    /** Registers or clears the optional island governance/routing policy (e.g. AetherSky bank). */
    default void registerRoutingPolicy(@Nullable IncomeRoutingPolicyProvider provider) {}

    default @Nullable IncomeRoutingPolicyProvider routingPolicy() { return null; }

    /** Routes an expense across player wallet and optional island treasury in a single atomic transfer. */
    default RoutedTransferReceipt routeExpense(ExpenseRequest request) {
        IncomeRoutingPolicyProvider policy = routingPolicy();
        if (policy != null) {
            RoutingPlan plan = policy.planExpense(request, this);
            if (!plan.allowed()) {
                return RoutedTransferReceipt.rejected(request.txId(),
                        plan.error() != null ? plan.error() : EconomyError.ROUTING_REJECTED, plan.islandId());
            }
            TransferReceipt receipt = executeAtomic(new MultiLegTransfer(
                    request.txId(), request.channel(), request.sourcePlugin(),
                    request.actorId() != null ? request.actorId() : request.ownerId(),
                    plan.legs(), request.coalesceAuditLog(), request.note()));
            if (receipt.success() && plan.onCommitted() != null) {
                plan.onCommitted().run();
            }
            return new RoutedTransferReceipt(receipt, plan.islandId(), plan.treasuryDeltaMinor(),
                    plan.walletDeltaMinor(), plan.rentDeltaMinor(), plan.rentIslandId());
        }
        if (request.fundingPolicy() == FundingPolicy.TREASURY_ONLY) {
            return RoutedTransferReceipt.rejected(request.txId(), EconomyError.INSUFFICIENT_FUNDS, request.explicitIslandId());
        }
        AccountId payer = AccountId.player(request.ownerId());
        long cap = currencies().require(request.currency()).maxBalanceMinor();
        TransferReceipt receipt = executeAtomic(new MultiLegTransfer(
                request.txId(), request.channel(), request.sourcePlugin(),
                request.actorId() != null ? request.actorId() : request.ownerId(),
                List.of(
                        new LedgerLeg(payer, request.currency(), -request.amountMinor(), true, cap),
                        new LedgerLeg(request.destination(), request.currency(), request.amountMinor(), false, Long.MAX_VALUE)
                ),
                request.coalesceAuditLog(), request.note()));
        return new RoutedTransferReceipt(receipt, null, 0L,
                receipt.success() ? -request.amountMinor() : 0L, 0L, null);
    }

    /** Routes income across optional island treasury, tenant rent, and player wallet in a single atomic transfer. */
    default RoutedTransferReceipt routeIncome(IncomeRequest request) {
        var batch = routeIncomeBatch(List.of(request));
        return batch.receipt().success() ? batch.payouts().get(request.currency())
                : RoutedTransferReceipt.rejected(request.txId(), batch.receipt().error(), batch.rejectedIslandId());
    }

    /** One sale, one transaction ID, one atomic ledger write across all currencies. */
    default IncomeBatchReceipt routeIncomeBatch(List<IncomeRequest> requests) {
        if (requests.isEmpty()) throw new IllegalArgumentException("Empty income batch");
        IncomeRequest sale = requests.getFirst();
        IncomeRoutingPolicyProvider policy = routingPolicy();
        var plans = new LinkedHashMap<CurrencyId, RoutingPlan>();
        var legs = new ArrayList<LedgerLeg>();
        for (IncomeRequest request : requests) {
            if (!sale.txId().equals(request.txId()) || sale.channel() != request.channel()
                    || !sale.sourcePlugin().equals(request.sourcePlugin()) || !sale.ownerId().equals(request.ownerId())
                    || !Objects.equals(sale.actorId(), request.actorId()) || !Objects.equals(sale.note(), request.note())
                    || sale.coalesceAuditLog() != request.coalesceAuditLog() || plans.containsKey(request.currency())) {
                throw new IllegalArgumentException("Expected one request per currency for the same sale");
            }
            RoutingPlan plan = policy == null ? directIncome(request) : policy.planIncome(request, this);
            if (!plan.allowed()) {
                var error = plan.error() == null ? EconomyError.ROUTING_REJECTED : plan.error();
                return IncomeBatchReceipt.rejected(TransferReceipt.rejected(sale.txId(), error), plan.islandId());
            }
            if (plan.legs().size() < 2 || plan.legs().stream().anyMatch(l -> !request.currency().equals(l.currency()))) {
                return IncomeBatchReceipt.rejected(TransferReceipt.rejected(sale.txId(), EconomyError.ROUTING_REJECTED),
                        plan.islandId());
            }
            plans.put(request.currency(), plan);
            legs.addAll(plan.legs());
        }
        var receipt = executeAtomic(new MultiLegTransfer(sale.txId(), sale.channel(), sale.sourcePlugin(),
                sale.actorId() != null ? sale.actorId() : sale.ownerId(), legs, sale.coalesceAuditLog(), sale.note()));
        if (!receipt.success()) return IncomeBatchReceipt.rejected(receipt, plans.get(sale.currency()).islandId());
        var payouts = new LinkedHashMap<CurrencyId, RoutedTransferReceipt>();
        plans.forEach((currency, plan) -> {
            payouts.put(currency, new RoutedTransferReceipt(receipt, plan.islandId(), plan.treasuryDeltaMinor(),
                    plan.walletDeltaMinor(), plan.rentDeltaMinor(), plan.rentIslandId()));
            if (plan.onCommitted() != null) {
                try {
                    plan.onCommitted().run();
                } catch (RuntimeException failure) {
                    // A failed notification must not make the caller restore already-paid items.
                    System.getLogger(EconomyLedgerService.class.getName()).log(System.Logger.Level.ERROR,
                            "Income callback failed after commit " + sale.txId(), failure);
                }
            }
        });
        return new IncomeBatchReceipt(receipt, null, payouts);
    }

    private RoutingPlan directIncome(IncomeRequest request) {
        long cap = currencies().require(request.currency()).maxBalanceMinor();
        return RoutingPlan.allow(null, 0, request.amountMinor(), 0, null, List.of(
                new LedgerLeg(request.source(), request.currency(), -request.amountMinor(), false, Long.MAX_VALUE),
                new LedgerLeg(AccountId.player(request.ownerId()), request.currency(), request.amountMinor(), false, cap)
        ), null);
    }

    default long spendableMinor(UUID playerId, @Nullable UUID islandId, CurrencyId currency) {
        IncomeRoutingPolicyProvider policy = routingPolicy();
        if (policy != null) {
            return policy.spendableMinor(playerId, islandId, currency, this);
        }
        return balanceMinor(AccountId.player(playerId), currency);
    }

    /** O(1) in-memory M2 & 24h Faucet/Sink macro snapshot. */
    MacroSnapshot macroSnapshot(CurrencyId currency);
}
