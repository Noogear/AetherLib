package com.aether.objective;

import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Class-presence guarded bridge to optional {@code aether-economy} {@link com.aether.economy.LedgerOps},
 * shared across Achievements, Challenges, and Quests interactive settlements.
 */
final class EconomySettlement {
    private static final boolean PRESENT = isClassPresent("com.aether.economy.LedgerOps");

    record CurrencyCheck(@Nullable String currencyKey, BigDecimal amount) {}

    private EconomySettlement() {}

    static boolean isAvailable() {
        return PRESENT;
    }

    static boolean hasAll(Plugin host, Player player, List<CurrencyCheck> checks) {
        if (checks.isEmpty()) return true;
        if (!PRESENT) return false;
        return Bridge.hasAll(host, player, checks);
    }

    static boolean deductAll(Plugin host, Player player, List<CurrencyCheck> checks, UUID txId, String sinkNamespace, String reason) {
        if (checks.isEmpty()) return true;
        if (!PRESENT) return false;
        return Bridge.deductAll(host, player, checks, txId, sinkNamespace, reason);
    }

    private static boolean isClassPresent(String name) {
        try {
            Class.forName(name, false, EconomySettlement.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError missing) {
            return false;
        }
    }

    private static final class Bridge {
        private static List<com.aether.economy.LedgerOps.CurrencyAmount> convert(List<CurrencyCheck> checks) {
            var out = new ArrayList<com.aether.economy.LedgerOps.CurrencyAmount>(checks.size());
            for (CurrencyCheck c : checks) {
                out.add(new com.aether.economy.LedgerOps.CurrencyAmount(c.currencyKey(), c.amount()));
            }
            return out;
        }

        static boolean hasAll(Plugin host, Player player, List<CurrencyCheck> checks) {
            return com.aether.economy.LedgerOps.hasAllBalances(host, player.getUniqueId(), convert(checks));
        }

        static boolean deductAll(Plugin host, Player player, List<CurrencyCheck> checks,
                                 UUID txId, String sinkNamespace, String reason) {
            return com.aether.economy.LedgerOps.deductBatch(
                    host, player.getUniqueId(), convert(checks), txId, host.getName(), sinkNamespace, reason);
        }
    }
}
