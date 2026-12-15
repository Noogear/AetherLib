package com.aether.objective;

import com.aether.item.InventoryOps;
import com.aether.item.ItemMatcher;
import com.aether.trigger.action.TriggerActionLibrary;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;

/**
 * Single interactive objective settlement engine for Achievements, Challenges, and Quests.
 *
 * <p>Supports all five {@code interactive:*} channels ({@code checkmark}, {@code submit_item},
 * {@code submit_exp}, {@code submit_currency}, {@code nearby_scan}) in both atomic all-or-nothing
 * batch mode and incremental partial-progress mode. Callers MUST hold their per-owner lock while
 * invoking settlement methods.</p>
 */
public final class InteractiveSettlement {

    public record Request(
            Plugin host,
            Player player,
            TriggerActionLibrary actions,
            List<ObjectiveSpec> objectives,
            List<Double> currentCriteria,
            IntFunction<String> objectiveIdProvider,
            @Nullable Map<ObjectiveSpec, NearbyBlockScanner> scannerCache,
            String sinkNamespace,
            String txSeed,
            String reason
    ) {
        public Request {
            Objects.requireNonNull(host, "host");
            Objects.requireNonNull(player, "player");
            Objects.requireNonNull(actions, "actions");
            objectives = objectives == null ? List.of() : List.copyOf(objectives);
            currentCriteria = currentCriteria == null ? List.of() : List.copyOf(currentCriteria);
            Objects.requireNonNull(objectiveIdProvider, "objectiveIdProvider");
            sinkNamespace = sinkNamespace == null || sinkNamespace.isBlank() ? "aether-advancement" : sinkNamespace;
            txSeed = txSeed == null ? "" : txSeed;
            reason = reason == null ? "" : reason;
        }
    }

    public record AtomicOutcome(
            int completedIterations,
            List<Integer> touchedIndices,
            List<Double> beforeCriteria,
            List<Double> afterCriteria
    ) {
        public static final AtomicOutcome FAILED = new AtomicOutcome(0, List.of(), List.of(), List.of());

        public boolean succeeded() {
            return completedIterations > 0;
        }
    }

    public record IncrementalOutcome(
            boolean progressed,
            List<Integer> touchedIndices,
            List<Double> beforeCriteria,
            List<Double> afterCriteria
    ) {
        public static final IncrementalOutcome NONE = new IncrementalOutcome(false, List.of(), List.of(), List.of());
    }

    private InteractiveSettlement() {}

    /**
     * Executes up to {@code desiredIterations} atomic all-or-nothing hand-ins.
     *
     * <p>All inventory, EXP, currency, and nearby-scan checks are simulated first without mutating
     * game state. Currency deduction runs first on commit so a ledger rejection leaves inventory,
     * EXP, and world blocks/entities untouched.</p>
     */
    public static AtomicOutcome settleAtomicBatch(
            Request request,
            int desiredIterations,
            boolean exactRequired,
            @Nullable IntPredicate preCommitHook
    ) {
        if (desiredIterations < 1 || request.objectives().isEmpty()) {
            return AtomicOutcome.FAILED;
        }
        Player player = request.player();
        var inventory = player.getInventory();
        ItemStack[] workingInv = inventory == null ? new ItemStack[0] : cloneContents(inventory.getStorageContents());
        boolean invTouched = false;

        int startExpPts = player.calculateTotalExperiencePoints();
        int expPts = startExpPts;
        int startExpLvl = player.getLevel();
        int expLvl = startExpLvl;

        var totalCurrencyChecks = new ArrayList<EconomySettlement.CurrencyCheck>();
        var allBlocksToRemove = new ArrayList<Block>();
        var allEntitiesToRemove = new ArrayList<Entity>();
        var claimedBlocks = new HashSet<Block>();
        var claimedEntities = new HashSet<Entity>();
        var nonRemovingScanCache = new HashMap<ObjectiveSpec, Boolean>();

        List<Double> initialCriteria = normalizeCriteria(request.objectives().size(), request.currentCriteria());
        List<Integer> firstIterTouched = List.of();
        int completed = 0;

        for (int iter = 0; iter < desiredIterations; iter++) {
            ItemStack[] iterInv = cloneContents(workingInv);
            boolean iterInvTouched = false;
            int iterExpPts = expPts;
            int iterExpLvl = expLvl;
            var iterCurrency = new ArrayList<EconomySettlement.CurrencyCheck>();
            var iterBlocks = new ArrayList<Block>();
            var iterEntities = new ArrayList<Entity>();
            var iterClaimedBlocks = new HashSet<>(claimedBlocks);
            var iterClaimedEntities = new HashSet<>(claimedEntities);
            var iterTouched = new ArrayList<Integer>();

            boolean iterOk = true;
            boolean anyInteractive = false;
            List<Double> progress = iter == 0 ? initialCriteria : List.of();

            for (int idx = 0; idx < request.objectives().size(); idx++) {
                ObjectiveSpec obj = request.objectives().get(idx);
                double current = idx < progress.size() ? progress.get(idx) : 0.0;
                double remainingNeeded = Math.max(0.0, obj.target() - current);
                if (remainingNeeded <= 0.0) {
                    continue;
                }
                String trigger = obj.triggerId();
                String objId = request.objectiveIdProvider().apply(idx);

                switch (trigger) {
                    case InteractiveTriggerChannel.CHECKMARK -> {
                        var sig = InteractiveTriggerChannel.checkmark(player, objId);
                        if (!ObjectiveMatcher.matches(obj, sig, request.actions().enrich(sig))) {
                            iterOk = false;
                        } else {
                            iterTouched.add(idx);
                            anyInteractive = true;
                        }
                    }
                    case InteractiveTriggerChannel.SUBMIT_ITEM -> {
                        if (inventory == null) {
                            iterOk = false;
                            break;
                        }
                        int needed = (int) Math.ceil(remainingNeeded);
                        Object rawItem = obj.params().get("item");
                        var matcher = ItemMatcher.parseObject(rawItem);
                        if (!matcher.isValid()) {
                            iterOk = false;
                            break;
                        }
                        var sig = InteractiveTriggerChannel.submit(player, objId, String.valueOf(rawItem), needed);
                        if (!ObjectiveMatcher.matches(obj, sig, request.actions().enrich(sig))) {
                            iterOk = false;
                            break;
                        }
                        boolean consume = !Boolean.FALSE.equals(obj.params().get("consume"));
                        if (!takeFromArray(iterInv, matcher, needed, consume)) {
                            iterOk = false;
                            break;
                        }
                        if (consume) iterInvTouched = true;
                        iterTouched.add(idx);
                        anyInteractive = true;
                    }
                    case InteractiveTriggerChannel.SUBMIT_CURRENCY -> {
                        if (!EconomySettlement.isAvailable()) {
                            iterOk = false;
                            break;
                        }
                        String currency = obj.params().get("currency") instanceof String s && !s.isBlank() ? s : null;
                        var sig = InteractiveTriggerChannel.submitCurrency(player, objId, currency, remainingNeeded);
                        if (!ObjectiveMatcher.matches(obj, sig, request.actions().enrich(sig))) {
                            iterOk = false;
                            break;
                        }
                        boolean consume = !Boolean.FALSE.equals(obj.params().get("consume"));
                        var check = new EconomySettlement.CurrencyCheck(currency, BigDecimal.valueOf(remainingNeeded));
                        var cumulative = new ArrayList<EconomySettlement.CurrencyCheck>(
                                totalCurrencyChecks.size() + iterCurrency.size() + 1);
                        cumulative.addAll(totalCurrencyChecks);
                        cumulative.addAll(iterCurrency);
                        cumulative.add(check);
                        if (!EconomySettlement.hasAll(request.host(), player, cumulative)) {
                            iterOk = false;
                            break;
                        }
                        if (consume) iterCurrency.add(check);
                        iterTouched.add(idx);
                        anyInteractive = true;
                    }
                    case InteractiveTriggerChannel.SUBMIT_EXP -> {
                        int needed = (int) Math.ceil(remainingNeeded);
                        boolean levels = isLevelExpMode(obj.params());
                        boolean consume = !Boolean.FALSE.equals(obj.params().get("consume"));
                        var sig = InteractiveTriggerChannel.submitExp(player, objId, needed);
                        if (!ObjectiveMatcher.matches(obj, sig, request.actions().enrich(sig))) {
                            iterOk = false;
                            break;
                        }
                        if (levels) {
                            if (iterExpLvl < needed) {
                                iterOk = false;
                                break;
                            }
                            if (consume) iterExpLvl -= needed;
                        } else {
                            if (iterExpPts < needed) {
                                iterOk = false;
                                break;
                            }
                            if (consume) iterExpPts -= needed;
                        }
                        iterTouched.add(idx);
                        anyInteractive = true;
                    }
                    case InteractiveTriggerChannel.NEARBY_SCAN -> {
                        var sig = InteractiveTriggerChannel.nearbyScan(player, objId);
                        if (!ObjectiveMatcher.matches(obj, sig, request.actions().enrich(sig))) {
                            iterOk = false;
                            break;
                        }
                        NearbyBlockScanner scanner = NearbyBlockScanner.resolve(obj, request.scannerCache());
                        if (scanner.consumesWorld()) {
                            var match = scanner.scan(player, iterClaimedBlocks, iterClaimedEntities);
                            if (!match.matched()) {
                                iterOk = false;
                                break;
                            }
                            iterBlocks.addAll(match.blocksToRemove());
                            iterEntities.addAll(match.entitiesToRemove());
                            iterClaimedBlocks.addAll(match.blocksToRemove());
                            iterClaimedEntities.addAll(match.entitiesToRemove());
                        } else {
                            boolean ok = nonRemovingScanCache.computeIfAbsent(obj, _ -> scanner.matches(player));
                            if (!ok) {
                                iterOk = false;
                                break;
                            }
                        }
                        iterTouched.add(idx);
                        anyInteractive = true;
                    }
                    default -> {
                        // Passive objective not yet satisfied -> cannot complete atomically
                        iterOk = false;
                    }
                }
                if (!iterOk) break;
            }

            if (!iterOk || !anyInteractive) {
                if (exactRequired) return AtomicOutcome.FAILED;
                break;
            }
            if (iter == 0) {
                firstIterTouched = List.copyOf(iterTouched);
            }
            workingInv = iterInv;
            invTouched |= iterInvTouched;
            expPts = iterExpPts;
            expLvl = iterExpLvl;
            totalCurrencyChecks.addAll(iterCurrency);
            allBlocksToRemove.addAll(iterBlocks);
            allEntitiesToRemove.addAll(iterEntities);
            claimedBlocks = iterClaimedBlocks;
            claimedEntities = iterClaimedEntities;
            completed++;
        }

        if (completed == 0 || (exactRequired && completed != desiredIterations)) {
            return AtomicOutcome.FAILED;
        }

        if (preCommitHook != null && !preCommitHook.test(completed)) {
            return AtomicOutcome.FAILED;
        }

        // Commit economy deduction FIRST so failures leave inventory/exp/world completely untouched
        if (!totalCurrencyChecks.isEmpty()) {
            UUID txId = UUID.nameUUIDFromBytes((request.txSeed() + "/" + completed).getBytes(StandardCharsets.UTF_8));
            if (!EconomySettlement.deductAll(request.host(), player, totalCurrencyChecks,
                    txId, request.sinkNamespace(), request.reason())) {
                return AtomicOutcome.FAILED;
            }
        }
        if (invTouched && inventory != null) {
            inventory.setStorageContents(workingInv);
        }
        if (expPts != startExpPts) {
            player.setExperienceLevelAndProgress(expPts);
        }
        if (expLvl != startExpLvl) {
            player.setLevel(expLvl);
        }
        for (Block block : allBlocksToRemove) {
            block.setType(Material.AIR, false);
        }
        for (Entity entity : allEntitiesToRemove) {
            if (!(entity instanceof Player) && entity.isValid() && !entity.isDead()) {
                entity.remove();
            }
        }

        var afterCriteria = new ArrayList<Double>(initialCriteria);
        for (int idx : firstIterTouched) {
            afterCriteria.set(idx, request.objectives().get(idx).target());
        }
        return new AtomicOutcome(completed, firstIterTouched, initialCriteria, List.copyOf(afterCriteria));
    }

    /**
     * Executes incremental interactive hand-ins across either a single {@code targetObjectiveIndex}
     * (when non-null) or all unfinished interactive objectives (when null).
     */
    public static IncrementalOutcome settleIncremental(Request request, @Nullable Integer targetObjectiveIndex) {
        List<ObjectiveSpec> objectives = request.objectives();
        if (objectives.isEmpty()) return IncrementalOutcome.NONE;
        if (targetObjectiveIndex != null && (targetObjectiveIndex < 0 || targetObjectiveIndex >= objectives.size())) {
            return IncrementalOutcome.NONE;
        }

        List<Double> before = normalizeCriteria(objectives.size(), request.currentCriteria());
        var after = new ArrayList<Double>(before);
        var touched = new ArrayList<Integer>();
        Player player = request.player();
        var inventory = player.getInventory();

        int start = targetObjectiveIndex != null ? targetObjectiveIndex : 0;
        int end = targetObjectiveIndex != null ? targetObjectiveIndex + 1 : objectives.size();

        for (int idx = start; idx < end; idx++) {
            ObjectiveSpec obj = objectives.get(idx);
            double current = after.get(idx);
            double remaining = obj.target() - current;
            if (remaining <= 0.0) continue;
            String objId = request.objectiveIdProvider().apply(idx);

            switch (obj.triggerId()) {
                case InteractiveTriggerChannel.CHECKMARK -> {
                    var sig = InteractiveTriggerChannel.checkmark(player, objId);
                    if (ObjectiveMatcher.matches(obj, sig, request.actions().enrich(sig))) {
                        after.set(idx, obj.target());
                        touched.add(idx);
                    }
                }
                case InteractiveTriggerChannel.SUBMIT_ITEM -> {
                    if (inventory == null) continue;
                    Object rawItem = obj.params().get("item");
                    var matcher = ItemMatcher.parseObject(rawItem);
                    if (!matcher.isValid()) continue;
                    boolean consume = !Boolean.FALSE.equals(obj.params().get("consume"));
                    int needed = (int) Math.ceil(remaining);
                    int avail = InventoryOps.count(inventory, matcher, needed);
                    if (avail <= 0 || (!consume && avail < needed)) continue;
                    var sig = InteractiveTriggerChannel.submit(player, objId, String.valueOf(rawItem), avail);
                    if (!ObjectiveMatcher.matches(obj, sig, request.actions().enrich(sig))) continue;
                    if (!consume || InventoryOps.take(inventory, matcher, avail)) {
                        after.set(idx, Math.min(obj.target(), current + avail));
                        touched.add(idx);
                    }
                }
                case InteractiveTriggerChannel.SUBMIT_EXP -> {
                    boolean levels = isLevelExpMode(obj.params());
                    boolean consume = !Boolean.FALSE.equals(obj.params().get("consume"));
                    int needed = (int) Math.ceil(remaining);
                    int avail = levels ? player.getLevel() : player.calculateTotalExperiencePoints();
                    int take = Math.min(avail, needed);
                    if (take <= 0 || (!consume && avail < needed)) continue;
                    var sig = InteractiveTriggerChannel.submitExp(player, objId, take);
                    if (!ObjectiveMatcher.matches(obj, sig, request.actions().enrich(sig))) continue;
                    if (consume) {
                        if (levels) player.setLevel(avail - take);
                        else player.setExperienceLevelAndProgress(avail - take);
                    }
                    after.set(idx, Math.min(obj.target(), current + take));
                    touched.add(idx);
                }
                case InteractiveTriggerChannel.SUBMIT_CURRENCY -> {
                    if (!EconomySettlement.isAvailable()) continue;
                    String currency = obj.params().get("currency") instanceof String s && !s.isBlank() ? s : null;
                    boolean consume = !Boolean.FALSE.equals(obj.params().get("consume"));
                    var check = new EconomySettlement.CurrencyCheck(currency, BigDecimal.valueOf(remaining));
                    if (!EconomySettlement.hasAll(request.host(), player, List.of(check))) continue;
                    var sig = InteractiveTriggerChannel.submitCurrency(player, objId, currency, remaining);
                    if (!ObjectiveMatcher.matches(obj, sig, request.actions().enrich(sig))) continue;
                    UUID txId = UUID.nameUUIDFromBytes(
                            (request.txSeed() + "/inc/" + objId + "/" + System.nanoTime()).getBytes(StandardCharsets.UTF_8));
                    if (!consume || EconomySettlement.deductAll(request.host(), player, List.of(check),
                            txId, request.sinkNamespace(), request.reason())) {
                        after.set(idx, obj.target());
                        touched.add(idx);
                    }
                }
                case InteractiveTriggerChannel.NEARBY_SCAN -> {
                    var sig = InteractiveTriggerChannel.nearbyScan(player, objId);
                    if (!ObjectiveMatcher.matches(obj, sig, request.actions().enrich(sig))) continue;
                    NearbyBlockScanner scanner = NearbyBlockScanner.resolve(obj, request.scannerCache());
                    if (scanner.matchesAndApply(player)) {
                        after.set(idx, obj.target());
                        touched.add(idx);
                    }
                }
                default -> {}
            }
        }

        if (touched.isEmpty()) return IncrementalOutcome.NONE;
        return new IncrementalOutcome(true, List.copyOf(touched), before, List.copyOf(after));
    }

    private static List<Double> normalizeCriteria(int size, List<Double> source) {
        var list = new ArrayList<Double>(size);
        for (int i = 0; i < size; i++) {
            list.add(i < source.size() ? source.get(i) : 0.0);
        }
        return List.copyOf(list);
    }

    private static boolean isLevelExpMode(Map<String, Object> params) {
        if (Boolean.TRUE.equals(params.get("levels"))) return true;
        Object mode = params.get("unit");
        if (mode == null) mode = params.get("mode");
        if (mode == null) return false;
        String s = mode.toString().trim().toLowerCase(Locale.ROOT);
        return "level".equals(s) || "levels".equals(s);
    }

    private static ItemStack[] cloneContents(ItemStack[] source) {
        ItemStack[] copy = new ItemStack[source.length];
        for (int i = 0; i < source.length; i++) {
            copy[i] = source[i] == null ? null : source[i].clone();
        }
        return copy;
    }

    private static boolean takeFromArray(ItemStack[] storage, ItemMatcher matcher, int needed, boolean consume) {
        int remaining = needed;
        for (int slot = 0; slot < storage.length; slot++) {
            ItemStack item = storage[slot];
            if (!matcher.matches(item)) continue;
            int take = Math.min(remaining, item.getAmount());
            if (consume) {
                storage[slot] = take == item.getAmount() ? null : item.asQuantity(item.getAmount() - take);
            }
            remaining -= take;
            if (remaining == 0) return true;
        }
        return false;
    }
}
