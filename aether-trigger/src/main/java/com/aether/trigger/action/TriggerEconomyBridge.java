package com.aether.trigger.action;

import com.aether.action.ActionResult;
import com.aether.action.EvalContext;
import com.aether.runtime.hub.AetherServices;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Isolated optional economy bridge for {@link TriggerActionLibrary} (class-loaded only when
 * {@code aether-economy} is present at runtime).
 */
final class TriggerEconomyBridge {

    record CurrencyAmount(@Nullable String currencyKey, BigDecimal amount) {
        static CurrencyAmount parse(String raw) {
            String trimmed = raw.trim();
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

    private TriggerEconomyBridge() {}

    private static @Nullable com.aether.economy.ledger.CurrencySpec resolveCurrency(
            com.aether.economy.ledger.EconomyLedgerService ledger,
            @Nullable String currencyKey
    ) {
        if (currencyKey == null) return ledger.currencies().primary();
        return ledger.currencies().find(currencyKey).orElse(null);
    }

    static boolean hasMoney(Plugin host, Player player, CurrencyAmount req) {
        var ledger = AetherServices.find(host, com.aether.economy.ledger.EconomyLedgerService.class);
        if (ledger == null) return false;
        var currency = resolveCurrency(ledger, req.currencyKey());
        if (currency == null) return false;
        long required = req.amount().movePointRight(currency.scale()).longValueExact();
        return ledger.balanceMinor(com.aether.economy.ledger.AccountId.player(player.getUniqueId()), currency.id()) >= required;
    }

    static ActionResult execute(Plugin host, EvalContext ctx, CurrencyAmount req) {
        var ledger = AetherServices.find(host, com.aether.economy.ledger.EconomyLedgerService.class);
        Player actor = ctx.player();
        if (ledger == null || actor == null) return ActionResult.fail("ECONOMY_UNAVAILABLE", null);
        var currency = resolveCurrency(ledger, req.currencyKey());
        if (currency == null) return ActionResult.fail("UNKNOWN_CURRENCY", null);
        long delta = req.amount().movePointRight(currency.scale()).longValueExact();
        if (delta == 0L) return ActionResult.CONTINUE;
        UUID playerId = actor.getUniqueId();
        var counterparty = delta > 0L
                ? com.aether.economy.ledger.AccountId.systemMint("aether-trigger")
                : com.aether.economy.ledger.AccountId.taxSink("aether-trigger");
        UUID txId = ctx.attachment(TriggerActionLibrary.TRANSACTION);
        var receipt = ledger.executeAtomic(new com.aether.economy.ledger.MultiLegTransfer(
                txId == null ? UUID.randomUUID() : txId,
                com.aether.economy.ledger.TxChannel.ADMIN,
                host.getName(),
                playerId,
                List.of(
                        new com.aether.economy.ledger.LedgerLeg(
                                com.aether.economy.ledger.AccountId.player(playerId),
                                currency.id(), delta, delta < 0L, currency.maxBalanceMinor()),
                        new com.aether.economy.ledger.LedgerLeg(
                                counterparty, currency.id(), Math.negateExact(delta), false, Long.MAX_VALUE)),
                false,
                "trigger"));
        return receipt.success() ? ActionResult.CONTINUE : ActionResult.fail("ECONOMY_TRANSFER_FAILED", null);
    }
}
