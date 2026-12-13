package com.aether.economy.ledger;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Domain-neutral income/expense routing policy SPI (implemented by team/island treasury addons).
 * When absent, {@link EconomyLedgerService} routes all transfers directly against personal accounts.
 */
public interface IncomeRoutingPolicyProvider {
    RoutingPlan planExpense(ExpenseRequest request, EconomyLedgerService ledger);

    RoutingPlan planIncome(IncomeRequest request, EconomyLedgerService ledger);

    long spendableMinor(UUID playerId, @Nullable UUID treasuryId, CurrencyId currency, EconomyLedgerService ledger);
}
