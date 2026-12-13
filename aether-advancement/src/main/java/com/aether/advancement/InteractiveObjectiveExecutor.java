package com.aether.advancement;

import com.aether.advancement.event.AdvancementProgressEvent;
import com.aether.advancement.model.AdvancementNodeDef;
import com.aether.advancement.model.AdvancementNodeDef.ClaimPolicy;
import com.aether.advancement.objective.InteractiveTriggerChannel;
import com.aether.advancement.objective.NearbyScanHook;
import com.aether.advancement.objective.ObjectiveMatcher;
import com.aether.advancement.storage.AdvancementStorage;
import com.aether.advancement.storage.AdvancementStorage.Progress;
import com.aether.item.InventoryOps;
import com.aether.item.ItemMatcher;
import com.aether.runtime.PaperRuntime;
import com.aether.trigger.bus.TriggerSignal;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Executes single-objective and all-or-nothing atomic interactive advancement hand-ins
 * (checkmarks, items, EXP, multi-currency ledger deductions, and nearby scans)
 * extracted from {@link AdvancementEngine}.
 */
final class InteractiveObjectiveExecutor {

    private static final boolean ECONOMY_PRESENT = isClassPresent("com.aether.economy.ledger.EconomyLedgerService");

    private final AdvancementEngine engine;
    private final Plugin host;
    private final AdvancementStorage storage;

    InteractiveObjectiveExecutor(AdvancementEngine engine, Plugin host, AdvancementStorage storage) {
        this.engine = engine;
        this.host = host;
        this.storage = storage;
    }

    boolean interact(Player player, String nodeId, int index) {
        var snapshot = engine.catalog();
        var node = snapshot.nodes().get(nodeId);
        UUID id = player.getUniqueId();
        if (node == null || !engine.isNodeEffectivelyEnabled(snapshot, node)
                || index < 0 || index >= node.objectives().size()
                || !engine.parentsComplete(snapshot, node, id)) {
            return false;
        }
        var owner = engine.owner(node, id);
        if (owner == null) return false;
        var ctx = engine.hookContext(player, node, owner);
        if (!engine.requirements(node, player, ctx) || !engine.allowsTeamContribution(node, owner, id)) {
            engine.runDeny(player, node, owner);
            return false;
        }
        var progress = storage.progress(owner, node.id());
        if (progress != null && progress.done()) return false;
        var objective = node.objectives().get(index);
        double current = progress == null ? 0.0 : progress.current(index);
        double remaining = objective.target() - current;
        if (remaining <= 0) return false;

        return switch (objective.triggerId()) {
            case InteractiveTriggerChannel.CHECKMARK -> {
                var signal = InteractiveTriggerChannel.checkmark(player, node.objectiveId(index));
                if (!ObjectiveMatcher.matches(objective, signal, signal)) {
                    engine.runDeny(player, node, owner);
                    yield false;
                }
                yield engine.advance(player, node, owner, index, objective.target(), false, true, null);
            }
            case InteractiveTriggerChannel.SUBMIT_ITEM -> {
                var matcher = ItemMatcher.parseObject(objective.params().get("item"));
                boolean consume = !Boolean.FALSE.equals(objective.params().get("consume"));
                int needed = (int) Math.ceil(remaining);
                int available = InventoryOps.count(player.getInventory(), matcher, needed);
                if (available <= 0 || (!consume && available < needed)) {
                    engine.runDeny(player, node, owner);
                    yield false;
                }
                var signal = InteractiveTriggerChannel.submit(player, node.objectiveId(index),
                        String.valueOf(objective.params().get("item")), available);
                if (!ObjectiveMatcher.matches(objective, signal, signal)) {
                    engine.runDeny(player, node, owner);
                    yield false;
                }
                yield engine.advance(player, node, owner, index, available, false, true,
                        consume ? count -> InventoryOps.take(player.getInventory(), matcher, count) : null);
            }
            case InteractiveTriggerChannel.SUBMIT_EXP -> {
                boolean consume = !Boolean.FALSE.equals(objective.params().get("consume"));
                boolean levels = isLevelExpUnit(objective.params());
                int needed = (int) Math.ceil(remaining);
                int available = levels ? player.getLevel() : player.calculateTotalExperiencePoints();
                int take = Math.min(available, needed);
                if (take <= 0 || (!consume && available < needed)) {
                    engine.runDeny(player, node, owner);
                    yield false;
                }
                var signal = InteractiveTriggerChannel.submitExp(player, node.objectiveId(index), take);
                if (!ObjectiveMatcher.matches(objective, signal, signal)) {
                    engine.runDeny(player, node, owner);
                    yield false;
                }
                yield engine.advance(player, node, owner, index, take, false, true,
                        consume ? count -> deductExp(player, count, levels) : null);
            }
            case InteractiveTriggerChannel.SUBMIT_CURRENCY -> {
                if (!ECONOMY_PRESENT) {
                    engine.runDeny(player, node, owner);
                    yield false;
                }
                String currencyKey = objective.params().get("currency") instanceof String s && !s.isBlank() ? s : null;
                boolean consume = !Boolean.FALSE.equals(objective.params().get("consume"));
                var check = new EconomyBridge.CurrencyCheck(currencyKey, BigDecimal.valueOf(remaining));
                if (!EconomyBridge.hasAllCurrencies(host, player, List.of(check))) {
                    engine.runDeny(player, node, owner);
                    yield false;
                }
                var signal = InteractiveTriggerChannel.submitCurrency(player, node.objectiveId(index), currencyKey, remaining);
                if (!ObjectiveMatcher.matches(objective, signal, signal)) {
                    engine.runDeny(player, node, owner);
                    yield false;
                }
                if (consume && !EconomyBridge.deductAllCurrencies(host, player, List.of(check), "adv:" + node.id())) {
                    engine.runDeny(player, node, owner);
                    yield false;
                }
                yield engine.advance(player, node, owner, index, remaining, false, true, null);
            }
            case InteractiveTriggerChannel.NEARBY_SCAN -> {
                NearbyScanHook hook = engine.objectives().nearbyScanHook();
                if (hook == null || !hook.scan(player, objective.params())) {
                    engine.runDeny(player, node, owner);
                    yield false;
                }
                var signal = InteractiveTriggerChannel.nearbyScan(player, node.objectiveId(index));
                if (!ObjectiveMatcher.matches(objective, signal, signal)) {
                    engine.runDeny(player, node, owner);
                    yield false;
                }
                yield engine.advance(player, node, owner, index, objective.target(), false, true, null);
            }
            default -> false;
        };
    }

    boolean interactAllAtomic(Player player, String nodeId) {
        var snapshot = engine.catalog();
        var node = snapshot.nodes().get(nodeId);
        UUID id = player.getUniqueId();
        if (node == null || !engine.isNodeEffectivelyEnabled(snapshot, node) || !engine.parentsComplete(snapshot, node, id)) {
            return false;
        }
        var owner = engine.owner(node, id);
        if (owner == null) return false;
        var ctx = engine.hookContext(player, node, owner);
        if (!engine.requirements(node, player, ctx) || !engine.allowsTeamContribution(node, owner, id)) {
            engine.runDeny(player, node, owner);
            return false;
        }

        record ItemDeduction(ItemMatcher matcher, int amount, boolean consume) {}
        synchronized (engine.lock(owner)) {
            if (!owner.equals(engine.owner(node, id))) return false;
            var old = storage.progress(owner, node.id());
            if (old != null && old.done()) return false;

            var objectivesList = node.objectives();
            var itemDeductions = new ArrayList<ItemDeduction>();
            var currencyChecks = new ArrayList<EconomyBridge.CurrencyCheck>();
            var currencyConsumes = new ArrayList<EconomyBridge.CurrencyCheck>();
            int totalExpPointsNeeded = 0;
            int totalExpPointsConsume = 0;
            int totalExpLevelsNeeded = 0;
            int totalExpLevelsConsume = 0;
            var nearbyParams = new ArrayList<Map<String, Object>>();
            var activeIndices = new ArrayList<Integer>();

            for (int i = 0; i < objectivesList.size(); i++) {
                var spec = objectivesList.get(i);
                double cur = old == null ? 0.0 : old.current(i);
                if (cur >= spec.target()) continue;
                if (!InteractiveTriggerChannel.isInteractive(spec.triggerId())) {
                    engine.runDeny(player, node, owner);
                    return false;
                }
                double rem = spec.target() - cur;
                boolean consume = !Boolean.FALSE.equals(spec.params().get("consume"));
                TriggerSignal signal;
                switch (spec.triggerId()) {
                    case InteractiveTriggerChannel.CHECKMARK ->
                            signal = InteractiveTriggerChannel.checkmark(player, node.objectiveId(i));
                    case InteractiveTriggerChannel.SUBMIT_ITEM -> {
                        int needed = (int) Math.ceil(rem);
                        var matcher = ItemMatcher.parseObject(spec.params().get("item"));
                        itemDeductions.add(new ItemDeduction(matcher, needed, consume));
                        signal = InteractiveTriggerChannel.submit(player, node.objectiveId(i),
                                String.valueOf(spec.params().get("item")), needed);
                    }
                    case InteractiveTriggerChannel.SUBMIT_EXP -> {
                        int needed = (int) Math.ceil(rem);
                        if (isLevelExpUnit(spec.params())) {
                            totalExpLevelsNeeded += needed;
                            if (consume) totalExpLevelsConsume += needed;
                        } else {
                            totalExpPointsNeeded += needed;
                            if (consume) totalExpPointsConsume += needed;
                        }
                        signal = InteractiveTriggerChannel.submitExp(player, node.objectiveId(i), needed);
                    }
                    case InteractiveTriggerChannel.SUBMIT_CURRENCY -> {
                        if (!ECONOMY_PRESENT) {
                            engine.runDeny(player, node, owner);
                            return false;
                        }
                        String currencyKey = spec.params().get("currency") instanceof String s && !s.isBlank() ? s : null;
                        var check = new EconomyBridge.CurrencyCheck(currencyKey, BigDecimal.valueOf(rem));
                        currencyChecks.add(check);
                        if (consume) currencyConsumes.add(check);
                        signal = InteractiveTriggerChannel.submitCurrency(player, node.objectiveId(i), currencyKey, rem);
                    }
                    case InteractiveTriggerChannel.NEARBY_SCAN -> {
                        nearbyParams.add(spec.params());
                        signal = InteractiveTriggerChannel.nearbyScan(player, node.objectiveId(i));
                    }
                    default -> {
                        engine.runDeny(player, node, owner);
                        return false;
                    }
                }
                if (!ObjectiveMatcher.matches(spec, signal, signal)) {
                    engine.runDeny(player, node, owner);
                    return false;
                }
                activeIndices.add(i);
            }
            if (activeIndices.isEmpty()) return false;

            if (!itemDeductions.isEmpty()) {
                ItemStack[] rawContents = player.getInventory().getStorageContents();
                ItemStack[] sim = new ItemStack[rawContents.length];
                for (int i = 0; i < rawContents.length; i++) {
                    sim[i] = rawContents[i] == null ? null : rawContents[i].clone();
                }
                for (var req : itemDeductions) {
                    if (!simulateTake(sim, req.matcher, req.amount, req.consume)) {
                        engine.runDeny(player, node, owner);
                        return false;
                    }
                }
            }
            if (totalExpPointsNeeded > 0 && player.calculateTotalExperiencePoints() < totalExpPointsNeeded) {
                engine.runDeny(player, node, owner);
                return false;
            }
            if (totalExpLevelsNeeded > 0 && player.getLevel() < totalExpLevelsNeeded) {
                engine.runDeny(player, node, owner);
                return false;
            }
            if (!currencyChecks.isEmpty() && !EconomyBridge.hasAllCurrencies(host, player, currencyChecks)) {
                engine.runDeny(player, node, owner);
                return false;
            }
            if (!nearbyParams.isEmpty()) {
                NearbyScanHook hook = engine.objectives().nearbyScanHook();
                if (hook == null) {
                    engine.runDeny(player, node, owner);
                    return false;
                }
                for (var params : nearbyParams) {
                    if (!hook.scan(player, params)) {
                        engine.runDeny(player, node, owner);
                        return false;
                    }
                }
            }

            if (!currencyConsumes.isEmpty()
                    && !EconomyBridge.deductAllCurrencies(host, player, currencyConsumes, "adv:" + node.id())) {
                engine.runDeny(player, node, owner);
                return false;
            }
            if (totalExpPointsConsume > 0 && !deductExp(player, totalExpPointsConsume, false)) {
                engine.runDeny(player, node, owner);
                return false;
            }
            if (totalExpLevelsConsume > 0 && !deductExp(player, totalExpLevelsConsume, true)) {
                engine.runDeny(player, node, owner);
                return false;
            }
            for (var req : itemDeductions) {
                if (req.consume && !InventoryOps.take(player.getInventory(), req.matcher, req.amount)) {
                    engine.runDeny(player, node, owner);
                    return false;
                }
            }

            long now = System.currentTimeMillis();
            double[] beforeVals = new double[objectivesList.size()];
            double[] afterVals = new double[objectivesList.size()];
            boolean[] completed = {false};
            storage.update(owner, node.id(), prev -> {
                var criteria = new ArrayList<Double>(objectivesList.size());
                for (int i = 0; i < objectivesList.size(); i++) {
                    double b = prev == null ? 0.0 : prev.current(i);
                    beforeVals[i] = b;
                    criteria.add(b);
                }
                for (int idx : activeIndices) {
                    double t = objectivesList.get(idx).target();
                    criteria.set(idx, t);
                    afterVals[idx] = t;
                }
                completed[0] = node.goalsComplete(criteria);
                return new Progress(criteria, completed[0] ? now : 0, completed[0] ? id : null,
                        prev == null ? 1 : prev.version() + 1);
            });
            double totalContributed = 0.0;
            for (int idx : activeIndices) {
                totalContributed += Math.max(0.0, afterVals[idx] - beforeVals[idx]);
            }
            if (totalContributed > 0 && (node.trackContributions() || node.claimPolicy() == ClaimPolicy.CONTRIBUTED_MIN)) {
                storage.addContribution(owner, node.id(), id, totalContributed);
            }
            int lastIdx = activeIndices.getLast();
            for (int i = 0; i < activeIndices.size() - 1; i++) {
                int idx = activeIndices.get(i);
                PaperRuntime.callEvent(new AdvancementProgressEvent(
                        player, node, owner.type(), owner.scopeKey(), idx,
                        beforeVals[idx], afterVals[idx], objectivesList.get(idx).target(),
                        PaperRuntime.isCurrentThreadAsync()));
            }
            engine.onProgressChanged(player, node, owner, lastIdx, beforeVals[lastIdx], afterVals[lastIdx],
                    completed[0], now, true);
            return true;
        }
    }

    private static boolean simulateTake(ItemStack[] sim, ItemMatcher matcher, int needed, boolean consume) {
        int remaining = needed;
        for (int i = 0; i < sim.length && remaining > 0; i++) {
            ItemStack stack = sim[i];
            if (stack == null || stack.isEmpty() || !matcher.matches(stack)) continue;
            int take = Math.min(remaining, stack.getAmount());
            remaining -= take;
            if (consume) {
                int left = stack.getAmount() - take;
                if (left <= 0) sim[i] = null;
                else stack.setAmount(left);
            }
        }
        return remaining == 0;
    }

    private static boolean isLevelExpUnit(Map<String, Object> params) {
        Object unit = params.get("unit");
        return unit != null && ("level".equalsIgnoreCase(unit.toString()) || "levels".equalsIgnoreCase(unit.toString()));
    }

    private static boolean deductExp(Player player, int amount, boolean levels) {
        if (amount <= 0) return true;
        if (levels) {
            int current = player.getLevel();
            if (current < amount) return false;
            player.setLevel(current - amount);
            return true;
        }
        int total = player.calculateTotalExperiencePoints();
        if (total < amount) return false;
        player.setExperienceLevelAndProgress(total - amount);
        return true;
    }

    private static boolean isClassPresent(String name) {
        try {
            Class.forName(name, false, InteractiveObjectiveExecutor.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError missing) {
            return false;
        }
    }

    /** Optional bridge to {@code aether-economy}; class-loaded only when {@code ECONOMY_PRESENT} is true. */
    private static final class EconomyBridge {
        record CurrencyCheck(@Nullable String currencyKey, BigDecimal amount) {}

        private static @Nullable com.aether.economy.ledger.CurrencySpec resolveCurrency(
                com.aether.economy.ledger.EconomyLedgerService ledger,
                @Nullable String currencyKey
        ) {
            if (currencyKey == null) return ledger.currencies().primary();
            return ledger.currencies().find(currencyKey).orElse(null);
        }

        private static @Nullable Map<com.aether.economy.ledger.CurrencySpec, Long> aggregate(
                com.aether.economy.ledger.EconomyLedgerService ledger,
                List<CurrencyCheck> checks
        ) {
            var totals = new LinkedHashMap<com.aether.economy.ledger.CurrencySpec, Long>();
            for (var check : checks) {
                var spec = resolveCurrency(ledger, check.currencyKey());
                if (spec == null) return null;
                long minor;
                try {
                    minor = check.amount().movePointRight(spec.scale()).longValueExact();
                } catch (ArithmeticException overflow) {
                    return null;
                }
                if (minor <= 0) return null;
                totals.merge(spec, minor, Math::addExact);
            }
            return totals;
        }

        static boolean hasAllCurrencies(Plugin host, Player player, List<CurrencyCheck> checks) {
            if (host.getServer() == null) return false;
            var ledger = com.aether.runtime.hub.AetherServices.find(host, com.aether.economy.ledger.EconomyLedgerService.class);
            if (ledger == null) return false;
            var totals = aggregate(ledger, checks);
            if (totals == null) return false;
            var account = com.aether.economy.ledger.AccountId.player(player.getUniqueId());
            for (var entry : totals.entrySet()) {
                if (ledger.balanceMinor(account, entry.getKey().id()) < entry.getValue()) return false;
            }
            return true;
        }

        static boolean deductAllCurrencies(Plugin host, Player player, List<CurrencyCheck> checks, String reason) {
            if (host.getServer() == null) return false;
            var ledger = com.aether.runtime.hub.AetherServices.find(host, com.aether.economy.ledger.EconomyLedgerService.class);
            if (ledger == null) return false;
            var totals = aggregate(ledger, checks);
            if (totals == null || totals.isEmpty()) return false;
            UUID playerId = player.getUniqueId();
            var playerAccount = com.aether.economy.ledger.AccountId.player(playerId);
            var sink = com.aether.economy.ledger.AccountId.taxSink("aether-advancement");
            var legs = new ArrayList<com.aether.economy.ledger.LedgerLeg>(totals.size() * 2);
            for (var entry : totals.entrySet()) {
                var spec = entry.getKey();
                long minor = entry.getValue();
                legs.add(new com.aether.economy.ledger.LedgerLeg(playerAccount, spec.id(), -minor, true, spec.maxBalanceMinor()));
                legs.add(new com.aether.economy.ledger.LedgerLeg(sink, spec.id(), minor, false, Long.MAX_VALUE));
            }
            var receipt = ledger.executeAtomic(new com.aether.economy.ledger.MultiLegTransfer(
                    UUID.randomUUID(),
                    com.aether.economy.ledger.TxChannel.ADMIN,
                    host.getName(),
                    playerId,
                    legs,
                    false,
                    reason));
            return receipt.success();
        }
    }
}
