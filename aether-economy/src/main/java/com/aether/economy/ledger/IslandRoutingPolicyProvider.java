package com.aether.economy.ledger;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Governance & routing policy SPI implemented by AetherSky's bank addon.
 * When absent (e.g. standalone OneBlock without island banks), {@link EconomyLedgerService}
 * routes all transfers directly against personal {@link AccountType#PLAYER} accounts.
 */
public interface IslandRoutingPolicyProvider {
    RoutingPlan planExpense(ExpenseRequest request, EconomyLedgerService ledger);

    RoutingPlan planIncome(IncomeRequest request, EconomyLedgerService ledger);

    long spendableMinor(UUID playerId, @Nullable UUID islandId, CurrencyId currency, EconomyLedgerService ledger);
}
