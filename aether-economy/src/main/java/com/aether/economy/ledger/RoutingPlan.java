package com.aether.economy.ledger;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Result of consulting {@link IslandRoutingPolicyProvider} before executing an atomic transfer. */
public record RoutingPlan(
        boolean allowed,
        @Nullable EconomyError error,
        @Nullable UUID islandId,
        long treasuryDeltaMinor,
        long walletDeltaMinor,
        long rentDeltaMinor,
        @Nullable UUID rentIslandId,
        List<LedgerLeg> legs,
        @Nullable Runnable onCommitted
) {
    public RoutingPlan {
        legs = legs == null ? List.of() : List.copyOf(legs);
    }

    public static RoutingPlan allow(@Nullable UUID islandId, long treasuryDeltaMinor, long walletDeltaMinor,
                                    long rentDeltaMinor, @Nullable UUID rentIslandId,
                                    List<LedgerLeg> legs, @Nullable Runnable onCommitted) {
        return new RoutingPlan(true, null, islandId, treasuryDeltaMinor, walletDeltaMinor,
                rentDeltaMinor, rentIslandId, Objects.requireNonNull(legs, "legs"), onCommitted);
    }

    public static RoutingPlan reject(EconomyError error, @Nullable UUID islandId) {
        return new RoutingPlan(false, Objects.requireNonNull(error, "error"), islandId,
                0L, 0L, 0L, null, List.of(), null);
    }
}
