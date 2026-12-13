package com.aether.economy;

import com.aether.economy.ledger.AccountId;
import com.aether.economy.ledger.CurrencyId;
import com.aether.economy.ledger.CurrencySpec;
import com.aether.economy.ledger.EconomyLedgerService;
import com.aether.economy.ledger.LedgerLeg;
import com.aether.economy.ledger.MultiLegTransfer;
import com.aether.economy.ledger.TransferReceipt;
import com.aether.economy.ledger.TxChannel;
import com.aether.runtime.hub.AetherServices;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Shared zero-lock bridge over {@link EconomyLedgerService} backed by {@link AetherServices#watch(Class)}
 * and {@link MoneyMath128}, eliminating repeated {@code ServicesManager.load(...)} and {@code BigDecimal}
 * allocations across {@code aether-trigger}, {@code aether-advancement}, and business plugins.
 */
public final class EconomyActionBridge {

    private final AetherServices.ServiceRef<EconomyLedgerService> ledgerRef =
            AetherServices.watch(EconomyLedgerService.class);

    public @Nullable EconomyLedgerService ledger() {
        return ledgerRef.get();
    }

    public boolean isAvailable() {
        return ledgerRef.get() != null;
    }

    public long balanceMinor(UUID playerId, @Nullable String currencyKey) {
        EconomyLedgerService ledger = ledgerRef.get();
        if (ledger == null || playerId == null) return 0L;
        CurrencySpec spec = resolveCurrency(ledger, currencyKey);
        return spec == null ? 0L : ledger.balanceMinor(AccountId.player(playerId), spec.id());
    }

    public boolean deposit(UUID playerId, double amount, @Nullable String currencyKey, String sourcePlugin, String note) {
        EconomyLedgerService ledger = ledgerRef.get();
        if (ledger == null || playerId == null || !Double.isFinite(amount) || amount <= 0.0) return false;
        CurrencySpec spec = resolveCurrency(ledger, currencyKey);
        if (spec == null) return false;
        long minor = toMinor(amount, spec.scale());
        if (minor <= 0L) return false;
        AccountId playerAcc = AccountId.player(playerId);
        AccountId mint = AccountId.systemMint(Objects.requireNonNullElse(sourcePlugin, "aether"));
        TransferReceipt receipt = ledger.executeAtomic(new MultiLegTransfer(
                UUID.randomUUID(),
                TxChannel.ADMIN,
                Objects.requireNonNullElse(sourcePlugin, "AetherLib"),
                playerId,
                List.of(
                        new LedgerLeg(mint, spec.id(), -minor, false, Long.MAX_VALUE),
                        new LedgerLeg(playerAcc, spec.id(), minor, false, Long.MAX_VALUE)
                ),
                true,
                note
        ));
        return receipt.success();
    }

    public boolean withdraw(UUID playerId, double amount, @Nullable String currencyKey, String sourcePlugin, String note) {
        EconomyLedgerService ledger = ledgerRef.get();
        if (ledger == null || playerId == null || !Double.isFinite(amount) || amount <= 0.0) return false;
        CurrencySpec spec = resolveCurrency(ledger, currencyKey);
        if (spec == null) return false;
        long minor = toMinor(amount, spec.scale());
        if (minor <= 0L) return false;
        AccountId playerAcc = AccountId.player(playerId);
        AccountId sink = AccountId.taxSink(Objects.requireNonNullElse(sourcePlugin, "aether"));
        TransferReceipt receipt = ledger.executeAtomic(new MultiLegTransfer(
                UUID.randomUUID(),
                TxChannel.ADMIN,
                Objects.requireNonNullElse(sourcePlugin, "AetherLib"),
                playerId,
                List.of(
                        new LedgerLeg(playerAcc, spec.id(), -minor, true, Long.MAX_VALUE),
                        new LedgerLeg(sink, spec.id(), minor, false, Long.MAX_VALUE)
                ),
                true,
                note
        ));
        return receipt.success();
    }

    private static @Nullable CurrencySpec resolveCurrency(EconomyLedgerService ledger, @Nullable String currencyKey) {
        if (currencyKey == null || currencyKey.isBlank()) {
            return ledger.currencies().primary();
        }
        return ledger.currencies().find(currencyKey).orElse(null);
    }

    private static long toMinor(double amount, int scale) {
        long factor = 1L;
        for (int i = 0; i < Math.max(0, Math.min(scale, 9)); i++) {
            factor *= 10L;
        }
        double scaled = amount * factor;
        if (!Double.isFinite(scaled) || scaled <= 0.0) return 0L;
        return scaled >= (double) Long.MAX_VALUE ? Long.MAX_VALUE : Math.round(scaled);
    }
}
