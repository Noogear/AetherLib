package com.aether.trigger.action.type;

import com.aether.action.Action;
import com.aether.action.ActionKeys;
import com.aether.action.ActionRegistry;
import com.aether.action.ActionResult;
import com.aether.action.ActionType;
import com.aether.action.EvalContext;
import com.aether.action.delivery.DisplayableReward;
import com.aether.action.delivery.RewardDisplay;
import com.aether.action.meta.ActionRole;
import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.item.InventoryOps;
import com.aether.trigger.action.TriggerActionCaches;
import com.aether.trigger.action.TriggerActionLibrary;
import com.aether.trigger.target.TargetSelector;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import org.jetbrains.annotations.Nullable;

import java.util.function.BiFunction;
import java.util.function.Function;

import static com.aether.trigger.action.TriggerActionCaches.finiteDouble;
import static com.aether.trigger.action.TriggerActionCaches.nonNegative;
import static com.aether.trigger.action.TriggerActionCaches.nonNegativeDouble;
import static com.aether.trigger.action.TriggerActionCaches.parsePositiveDouble;

/**
 * Registers player reward, inventory, vitality, combat, and movement trigger actions into {@link ActionRegistry}.
 */
public final class PlayerAndRewardActions {

    private interface DisplayableAction extends Action, DisplayableReward {}

    private record LaunchArgs(double forward, double up) {}

    private final ActionRegistry registry;
    private final TriggerActionCaches caches;
    private final BiFunction<EvalContext, String, ActionResult> moneyExecutor;
    private final Function<String, String> moneyValidator;

    public PlayerAndRewardActions(
            ActionRegistry registry,
            TriggerActionCaches caches,
            Function<String, String> moneyValidator,
            BiFunction<EvalContext, String, ActionResult> moneyExecutor
    ) {
        this.registry = registry;
        this.caches = caches;
        this.moneyValidator = moneyValidator;
        this.moneyExecutor = moneyExecutor;
    }

    public void registerAll() {
        registry.registerIdempotent(ActionType.reward(ActionKeys.aether("give_item"), TriggerActionLibrary.GiveItem::new,
                ParamSpec.of("item", ParamType.ITEM_SPEC, true),
                ParamSpec.integer("amount", false, 1, 1.0, 2304.0)));
        action("take_item", ActionRole.WORLD_ENTITY, (ctx, arg) -> {
            var item = TriggerActionLibrary.ItemAmount.parse(arg);
            return ctx.player() != null && InventoryOps.take(ctx.player().getInventory(), caches.cachedMatcher(item.id()), item.amount())
                    ? ActionResult.CONTINUE : failure("ITEMS_MISSING");
        }, ParamSpec.of("item", ParamType.ITEM_SPEC, true), ParamSpec.integer("amount", false, 1, 1.0, 2304.0));

        registerParsedDisplayable("money", ActionRole.REWARD, "currency",
                moneyValidator,
                (validatedRaw, ctx) -> moneyExecutor.apply(ctx, validatedRaw),
                raw -> new RewardDisplay("currency", raw, raw),
                ParamSpec.decimal("amount", true, 100.0, null, null),
                ParamSpec.of("currency", ParamType.CURRENCY, false));
        registerParsedDisplayable("give_level", ActionRole.REWARD, "level",
                TriggerActionCaches::nonNegative,
                (delta, ctx) -> changeLevel(ctx, delta),
                delta -> new RewardDisplay("level", Integer.toString(delta), "+" + delta + " LVL"),
                ParamSpec.integer("levels", true, 1, 1.0, 1000.0));
        registerParsedDisplayable("give_exp", ActionRole.REWARD, "exp",
                TriggerActionCaches::nonNegative,
                (xp, ctx) -> {
                    Player player = ctx.player();
                    if (player == null) return failure("PLAYER_REQUIRED");
                    player.giveExp(xp);
                    return ActionResult.CONTINUE;
                },
                xp -> new RewardDisplay("exp", Integer.toString(xp), "+" + xp + " XP"),
                ParamSpec.integer("exp", true, 50, 1.0, 1000000.0));

        action("take_level", ActionRole.WORLD_ENTITY, (ctx, arg) -> changeLevel(ctx, -nonNegative(arg)),
                ParamSpec.integer("levels", true, 1, 1.0, 1000.0));
        action("take_exp", ActionRole.WORLD_ENTITY, (ctx, arg) -> {
            Player player = ctx.player();
            if (player == null) return failure("PLAYER_REQUIRED");
            player.setExperienceLevelAndProgress(Math.max(0, player.calculateTotalExperiencePoints() - nonNegative(arg)));
            return ActionResult.CONTINUE;
        }, ParamSpec.integer("exp", true, 50, 1.0, 1000000.0));
        action("heal", ActionRole.WORLD_ENTITY, (ctx, arg) -> {
            var actor = recipient(ctx);
            if (actor == null) return failure("ENTITY_REQUIRED");
            var health = actor.getAttribute(Attribute.MAX_HEALTH);
            if (health == null) return failure("HEALTH_UNAVAILABLE");
            double amount = arg.isBlank() ? health.getValue() : Double.parseDouble(arg.trim());
            if (!Double.isFinite(amount) || amount < 0) return failure("INVALID_ACTION_ARGUMENT");
            actor.setHealth(Math.min(health.getValue(), actor.getHealth() + amount));
            return ActionResult.CONTINUE;
        }, ParamSpec.decimal("amount", false, null, 0.0, 1024.0));
        action("feed", ActionRole.WORLD_ENTITY, (ctx, arg) -> {
            if (ctx.player() == null) return failure("PLAYER_REQUIRED");
            int food = arg.isBlank() ? 20 : nonNegative(arg);
            ctx.player().setFoodLevel(Math.clamp((long) ctx.player().getFoodLevel() + food, 0, 20));
            return ActionResult.CONTINUE;
        }, ParamSpec.integer("amount", false, 20, 0.0, 20.0));

        registerParsed("damage", ActionRole.WORLD_ENTITY, TriggerActionCaches::parsePositiveDouble, (amount, ctx) -> {
            var actor = recipient(ctx);
            if (actor == null) return failure("ENTITY_REQUIRED");
            actor.damage(amount);
            return ActionResult.CONTINUE;
        }, ParamSpec.decimal("amount", true, 2.0, 0.1, 10000.0));
        registerParsed("velocity", ActionRole.WORLD_ENTITY, PlayerAndRewardActions::parseVector3, (vec, ctx) -> {
            var actor = recipient(ctx);
            if (actor == null) return failure("ENTITY_REQUIRED");
            actor.setVelocity(new Vector(vec[0], vec[1], vec[2]));
            return ActionResult.CONTINUE;
        }, ParamSpec.string("vector", true));
        registerParsed("launch", ActionRole.WORLD_ENTITY, PlayerAndRewardActions::parseLaunch, (launch, ctx) -> {
            var actor = recipient(ctx);
            if (actor == null) return failure("ENTITY_REQUIRED");
            var dir = actor.getLocation().getDirection();
            dir.setY(0.0);
            if (dir.lengthSquared() > 1e-6) dir.normalize().multiply(launch.forward());
            else dir.zero();
            dir.setY(launch.up());
            actor.setVelocity(dir);
            return ActionResult.CONTINUE;
        }, ParamSpec.string("impulse", true));
    }

    private void action(String id, ActionRole role, BiFunction<EvalContext, String, ActionResult> execute, ParamSpec... params) {
        registry.registerIdempotent(ActionType.of(ActionKeys.aether(id), role, raw -> {
            boolean dynamic = ActionType.hasDynamicToken(raw);
            return ctx -> {
                try { return execute.apply(ctx, dynamic ? ctx.expand(raw) : raw); }
                catch (IllegalArgumentException | ArithmeticException error) { return failure("INVALID_ACTION_ARGUMENT"); }
            };
        }, params));
    }

    private <A> void registerParsed(
            String id, ActionRole role, Function<String, A> parser,
            BiFunction<A, EvalContext, ActionResult> body, ParamSpec... params
    ) {
        registry.registerIdempotent(ActionType.of(ActionKeys.aether(id), role, raw -> {
            if (!ActionType.hasDynamicToken(raw)) {
                final A fixed;
                try { fixed = parser.apply(raw); }
                catch (IllegalArgumentException | ArithmeticException error) { return _ -> failure("INVALID_ACTION_ARGUMENT"); }
                return ctx -> body.apply(fixed, ctx);
            }
            return ctx -> {
                try { return body.apply(parser.apply(ctx.expand(raw)), ctx); }
                catch (IllegalArgumentException | ArithmeticException error) { return failure("INVALID_ACTION_ARGUMENT"); }
            };
        }, params));
    }

    private <A> void registerParsedDisplayable(
            String id, ActionRole role, String kind, Function<String, A> parser,
            BiFunction<A, EvalContext, ActionResult> execute,
            Function<A, RewardDisplay> displayFactory, ParamSpec... params
    ) {
        registry.registerIdempotent(ActionType.of(ActionKeys.aether(id), role, raw -> {
            if (!ActionType.hasDynamicToken(raw)) {
                final A fixed;
                final RewardDisplay staticDisplay;
                try {
                    fixed = parser.apply(raw);
                    staticDisplay = displayFactory.apply(fixed);
                } catch (RuntimeException error) {
                    return invalidDisplayable(kind, raw);
                }
                return new DisplayableAction() {
                    @Override public ActionResult execute(EvalContext ctx) { return execute.apply(fixed, ctx); }
                    @Override public RewardDisplay display(EvalContext ctx) { return staticDisplay; }
                };
            }
            return new DisplayableAction() {
                @Override public ActionResult execute(EvalContext ctx) {
                    try { return execute.apply(parser.apply(ctx.expand(raw)), ctx); }
                    catch (IllegalArgumentException | ArithmeticException error) { return failure("INVALID_ACTION_ARGUMENT"); }
                }
                @Override public RewardDisplay display(EvalContext ctx) {
                    try { return displayFactory.apply(parser.apply(ctx.expand(raw))); }
                    catch (RuntimeException error) { return new RewardDisplay(kind, raw, raw); }
                }
            };
        }, params));
    }

    private static DisplayableAction invalidDisplayable(String kind, String raw) {
        return new DisplayableAction() {
            @Override public ActionResult execute(EvalContext ctx) { return failure("INVALID_ACTION_ARGUMENT"); }
            @Override public RewardDisplay display(EvalContext ctx) { return new RewardDisplay(kind, raw, raw); }
        };
    }

    private static ActionResult changeLevel(EvalContext context, int delta) {
        Player player = context.player();
        if (player == null) return failure("PLAYER_REQUIRED");
        player.setLevel(Math.clamp((long) player.getLevel() + delta, 0, Integer.MAX_VALUE));
        return ActionResult.CONTINUE;
    }

    private static double[] parseVector3(String text) {
        String[] parts = text.trim().split("\\s+");
        if (parts.length != 3) throw new IllegalArgumentException("Expected 3 vector components");
        return new double[]{finiteDouble(parts[0]), finiteDouble(parts[1]), finiteDouble(parts[2])};
    }

    private static LaunchArgs parseLaunch(String text) {
        String[] parts = text.trim().split("\\s+");
        if (parts.length != 2) throw new IllegalArgumentException("Expected <forward> <up>");
        return new LaunchArgs(nonNegativeDouble(parts[0]), finiteDouble(parts[1]));
    }

    static @Nullable LivingEntity recipient(EvalContext context) {
        var selected = context.attachment(TargetSelector.RECIPIENT);
        return selected == null ? context.player() : selected;
    }

    static ActionResult failure(String code) {
        return ActionResult.fail(code, null);
    }
}
