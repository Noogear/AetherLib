package com.aether.economy;

import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Explicit money routing for gameplay. All amounts are in minor currency units. */
public interface AetherEconomySPI {
    int SPI_VERSION = 2;

    enum FundingPolicy { WALLET_ONLY, TREASURY_ONLY, TREASURY_FIRST, WALLET_FIRST }

    enum MachineOwnershipMode { STRICT_OWN_ISLAND, TENANT_REVENUE_SHARE, FREE_WORLD_PERSONAL }

    enum TxCategory {
        MANUAL_DEPOSIT, MANUAL_WITHDRAW,
        MACHINE_SALE, TENANT_RENT,
        SHOP_INCOME, SHOP_EXPENSE,
        ISLAND_ACTION, ISLAND_UPGRADE, ISLAND_BUFF_UPKEEP,
        MINION_PURCHASE, MINION_UPGRADE,
        DIVIDEND, INTEREST, UPKEEP,
        REFUND, ADMIN_ADJUST, LIQUIDATION
    }

    record AnchorLocation(String world, int x, int y, int z) {}

    record TxContext(UUID txId, String sourcePlugin, TxCategory category, UUID ownerId,
                     @Nullable UUID actorId, @Nullable UUID explicitIslandId, @Nullable AnchorLocation anchor,
                     FundingPolicy fundingPolicy, boolean enforceDailyBudget, boolean allowOverdraft, String note) {}

    record SplitAllocation(@Nullable UUID islandId, long treasuryDeltaScaled,
                           @Nullable UUID walletPlayerId, long walletDeltaScaled, long overflowScaled,
                           @Nullable UUID rentIslandId, long rentDeltaScaled) {
        public SplitAllocation(@Nullable UUID islandId, long treasuryDeltaScaled, @Nullable UUID walletPlayerId,
                               long walletDeltaScaled, long overflowScaled) {
            this(islandId, treasuryDeltaScaled, walletPlayerId, walletDeltaScaled, overflowScaled, null, 0);
        }
    }

    record TxReceipt(UUID txId, boolean success, @Nullable String errorCode, @Nullable SplitAllocation allocation) {}

    record ReservationToken(UUID txId, long reservedScaled, long expiresAtEpochMs) {}

    record ReservationResult(@Nullable ReservationToken token, @Nullable String errorCode,
                             @Nullable SplitAllocation preview) {
        public boolean ok() { return token != null; }
    }

    interface DebitHandle {
        TxReceipt receipt();
        CompletableFuture<TxReceipt> refund(String reason);
    }

    CompletableFuture<ReservationResult> reserveDeposit(TxContext context, long amount, Duration lease);
    CompletableFuture<TxReceipt> commitDeposit(ReservationToken token, long actualAmount);
    CompletableFuture<Void> cancelReservation(ReservationToken token, String reason);
    CompletableFuture<DebitHandle> beginDebit(TxContext context, long amount);

    default String routingSummary() { return ""; }

    long personalWalletBalanceScaled(UUID playerId);
    long treasuryBalanceScaled(UUID islandId);
    long spendableBalanceScaled(UUID playerId, @Nullable UUID islandId);
}
