package com.aether.economy.ledger;

import org.jetbrains.annotations.Nullable;

import java.util.List;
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
    default void registerRoutingPolicy(@Nullable IslandRoutingPolicyProvider provider) {}

    default @Nullable IslandRoutingPolicyProvider routingPolicy() { return null; }

    /** Routes an expense across player wallet and optional island treasury in a single atomic transfer. */
    default RoutedTransferReceipt routeExpense(ExpenseRequest request) {
        IslandRoutingPolicyProvider policy = routingPolicy();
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
        IslandRoutingPolicyProvider policy = routingPolicy();
        if (policy != null) {
            RoutingPlan plan = policy.planIncome(request, this);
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
        AccountId receiver = AccountId.player(request.ownerId());
        long cap = currencies().require(request.currency()).maxBalanceMinor();
        TransferReceipt receipt = executeAtomic(new MultiLegTransfer(
                request.txId(), request.channel(), request.sourcePlugin(),
                request.actorId() != null ? request.actorId() : request.ownerId(),
                List.of(
                        new LedgerLeg(request.source(), request.currency(), -request.amountMinor(), false, Long.MAX_VALUE),
                        new LedgerLeg(receiver, request.currency(), request.amountMinor(), false, cap)
                ),
                request.coalesceAuditLog(), request.note()));
        return new RoutedTransferReceipt(receipt, null, 0L,
                receipt.success() ? request.amountMinor() : 0L, 0L, null);
    }

    default long spendableMinor(UUID playerId, @Nullable UUID islandId, CurrencyId currency) {
        IslandRoutingPolicyProvider policy = routingPolicy();
        if (policy != null) {
            return policy.spendableMinor(playerId, islandId, currency, this);
        }
        return balanceMinor(AccountId.player(playerId), currency);
    }

    /** O(1) in-memory M2 & 24h Faucet/Sink macro snapshot. */
    MacroSnapshot macroSnapshot(CurrencyId currency);
}
