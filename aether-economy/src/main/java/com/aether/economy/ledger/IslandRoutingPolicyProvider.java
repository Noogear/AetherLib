package com.aether.economy.ledger;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Governance & routing policy SPI implemented by AetherSky's bank addon.
 * When absent (e.g. standalone OneBlock without island banks), {@link EconomyLedgerService}
 * routes all transfers directly against personal {@link AccountType#PLAYER} accounts.
 */
public interface IslandRoutingPolicyProvider extends IncomeRoutingPolicyProvider {
}
