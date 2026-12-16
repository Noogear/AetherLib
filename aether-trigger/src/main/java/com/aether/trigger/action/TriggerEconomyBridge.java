package com.aether.trigger.action;

import com.aether.action.ActionResult;
import com.aether.action.EvalContext;
import com.aether.economy.LedgerOps;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Isolated optional economy bridge for {@link TriggerActionLibrary} (class-loaded only when
 * {@code aether-economy} is present at runtime), delegating all ledger logic to {@link LedgerOps}.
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

    static boolean hasMoney(Plugin host, Player player, CurrencyAmount req) {
        return LedgerOps.hasBalance(host, player.getUniqueId(),
                new LedgerOps.CurrencyAmount(req.currencyKey(), req.amount()));
    }

    static ActionResult execute(Plugin host, EvalContext ctx, CurrencyAmount req) {
        Player actor = ctx.player();
        if (actor == null) return ActionResult.fail("ECONOMY_UNAVAILABLE", null);
        UUID txId = ctx.attachment(TriggerActionLibrary.TRANSACTION);
        return switch (LedgerOps.transferPlayer(
                host,
                actor.getUniqueId(),
                new LedgerOps.CurrencyAmount(req.currencyKey(), req.amount()),
                txId,
                host.getName(),
                "aether-trigger",
                "trigger"
        )) {
            case OK, ZERO -> ActionResult.CONTINUE;
            case ECONOMY_UNAVAILABLE -> ActionResult.fail("ECONOMY_UNAVAILABLE", null);
            case UNKNOWN_CURRENCY -> ActionResult.fail("UNKNOWN_CURRENCY", null);
            case FAILED -> ActionResult.fail("ECONOMY_TRANSFER_FAILED", null);
        };
    }
}
