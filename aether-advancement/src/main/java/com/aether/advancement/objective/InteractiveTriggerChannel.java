package com.aether.advancement.objective;

import com.aether.trigger.bus.TriggerSignal;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

public final class InteractiveTriggerChannel {
    public static final String CHECKMARK = "interactive:checkmark";
    public static final String SUBMIT_ITEM = "interactive:submit_item";
    public static final String SUBMIT_EXP = "interactive:submit_exp";
    public static final String SUBMIT_CURRENCY = "interactive:submit_currency";
    public static final String NEARBY_SCAN = "interactive:nearby_scan";

    private InteractiveTriggerChannel() {}

    public static boolean isInteractive(String triggerId) {
        return CHECKMARK.equals(triggerId)
                || SUBMIT_ITEM.equals(triggerId)
                || SUBMIT_EXP.equals(triggerId)
                || SUBMIT_CURRENCY.equals(triggerId)
                || NEARBY_SCAN.equals(triggerId);
    }

    public static TriggerSignal checkmark(Player player, String objective) {
        return TriggerSignal.of(CHECKMARK, player, Map.of(TriggerSignal.OBJECTIVE, objective), 1);
    }

    public static TriggerSignal submit(Player player, String objective, String item, int amount) {
        return TriggerSignal.of(SUBMIT_ITEM, player, Map.of(TriggerSignal.OBJECTIVE, objective, "item", item), amount);
    }

    public static TriggerSignal submitExp(Player player, String objective, int amount) {
        return TriggerSignal.of(SUBMIT_EXP, player, Map.of(TriggerSignal.OBJECTIVE, objective), amount);
    }

    public static TriggerSignal submitCurrency(Player player, String objective, @Nullable String currency, double amount) {
        Map<String, String> vars = currency == null || currency.isBlank()
                ? Map.of(TriggerSignal.OBJECTIVE, objective)
                : Map.of(TriggerSignal.OBJECTIVE, objective, "currency", currency);
        return TriggerSignal.of(SUBMIT_CURRENCY, player, vars, amount);
    }

    public static TriggerSignal nearbyScan(Player player, String objective) {
        return TriggerSignal.of(NEARBY_SCAN, player, Map.of(TriggerSignal.OBJECTIVE, objective), 1);
    }
}
