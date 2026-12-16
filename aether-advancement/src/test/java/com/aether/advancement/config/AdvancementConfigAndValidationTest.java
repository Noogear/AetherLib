package com.aether.advancement.config;

import com.aether.action.GroupDefinitions;

import com.aether.objective.ValidationException;

import com.aether.objective.ValidationDiagnostic;

import com.aether.action.Action;
import com.aether.action.ActionResult;
import com.aether.action.ConditionExpr;
import com.aether.action.EvalContext;
import com.aether.action.ReactionPlan;
import com.aether.advancement.layout.TreeLayoutEngine.Position;
import com.aether.advancement.model.AdvancementNodeDef;
import com.aether.advancement.model.AdvancementNodeDef.ClaimMode;
import com.aether.advancement.model.AdvancementNodeDef.ClaimPolicy;
import com.aether.objective.ObjectiveGroup;
import com.aether.advancement.model.AdvancementNodeDef.RewardScope;
import com.aether.advancement.model.AdvancementNodeDef.SoloPolicy;
import com.aether.advancement.model.AdvancementNodeDef.Visibility;
import com.aether.advancement.model.AdvancementTabDef;
import com.aether.advancement.model.MemberLeavePolicy;
import com.aether.advancement.model.PointMilestoneDef;
import com.aether.advancement.model.TeamDisbandPolicy;
import com.aether.objective.InteractiveTriggerChannel;
import com.aether.objective.ObjectiveMode;
import com.aether.objective.ObjectiveSpec;
import com.aether.packet.advancement.AdvancementFrame;
import com.aether.trigger.bus.TriggerSignal;
import com.aether.trigger.filter.AntiAbusePolicy;
import com.aether.trigger.filter.TriggerFilterCompiler;
import com.aether.trigger.scope.ScopeType;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AdvancementConfigAndValidationTest {

    @Test
    void validateDetailedCollectsAllErrorsInSinglePass() {
        var tab = new AdvancementTabDef("test:main", "test", "Main", "book", "stone", 0, false,
                ScopeType.PLAYER, Visibility.VANILLA, new Position(1, 1), "", true, "",
                ConditionExpr.ALWAYS_TRUE, ReactionPlan.EMPTY);
        var reservedTab = new AdvancementTabDef("minecraft:bad", "test", "Bad", "book", "stone", 1, false,
                ScopeType.PLAYER, Visibility.VANILLA, new Position(1, 1), "", true, "",
                ConditionExpr.ALWAYS_TRUE, ReactionPlan.EMPTY);

        var okObj = new ObjectiveSpec("vanilla:block_break", ConditionExpr.ALWAYS_TRUE, 1,
                ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT);
        var unknownTrigObj = new ObjectiveSpec("unknown:trig", ConditionExpr.ALWAYS_TRUE, 1,
                ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT);

        var badNode1 = new AdvancementNodeDef("minecraft:reserved_node", "test", "test:missing_tab", Set.of(),
                List.of("test:missing_parent", "test:missing_parent"), "Bad1", "", "book",
                AdvancementFrame.TASK, Visibility.ALWAYS, false, "", null, 5, ScopeType.PLAYER,
                SoloPolicy.LOCKED, RewardScope.PER_PLAYER, ClaimMode.AUTO, "claim_box",
                ClaimPolicy.ANY_MEMBER, false, false, List.of(unknownTrigObj),
                ReactionPlan.EMPTY, ReactionPlan.EMPTY, Map.of(),
                new AdvancementNodeDef.Rules(true, 99, ObjectiveGroup.MIN, 5, ConditionExpr.ALWAYS_TRUE,
                        ReactionPlan.EMPTY, ReactionPlan.EMPTY, ReactionPlan.EMPTY));

        var cycleA = new AdvancementNodeDef("test:cycle_a", "test", "test:main", Set.of(),
                List.of("test:cycle_b"), "A", "", "book", AdvancementFrame.TASK, Visibility.ALWAYS,
                false, "", null, 0, ScopeType.PLAYER, SoloPolicy.LOCKED, RewardScope.PER_PLAYER,
                ClaimMode.AUTO, "claim_box", ClaimPolicy.ANY_MEMBER, false, false, List.of(okObj),
                ReactionPlan.EMPTY, ReactionPlan.EMPTY);
        var cycleB = new AdvancementNodeDef("test:cycle_b", "test", "test:main", Set.of(),
                List.of("test:cycle_a"), "B", "", "book", AdvancementFrame.TASK, Visibility.ALWAYS,
                false, "", null, 0, ScopeType.PLAYER, SoloPolicy.LOCKED, RewardScope.PER_PLAYER,
                ClaimMode.AUTO, "claim_box", ClaimPolicy.ANY_MEMBER, false, false, List.of(okObj),
                ReactionPlan.EMPTY, ReactionPlan.EMPTY);

        var dupMilestone = new PointMilestoneDef(10, "M", ClaimMode.AUTO, "claim_box", ReactionPlan.EMPTY);

        var pack = new AdvancementPack(
                List.of(tab, tab, reservedTab),
                List.of(badNode1, cycleA, cycleA, cycleB),
                List.of(dupMilestone, dupMilestone)
        );

        var outcome = AdvancementValidator.validateDetailed(List.of(pack), "vanilla:block_break"::equals);
        assertFalse(outcome.isValid());
        assertNull(outcome.catalog());
        var messages = outcome.errors().stream().map(ValidationDiagnostic::message).toList();
        assertTrue(messages.size() >= 8, "Expected multiple diagnostics, got: " + messages);
        assertTrue(messages.stream().anyMatch(m -> m.contains("Duplicate tab")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("Duplicate node")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("Duplicate milestone")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("Reserved minecraft:")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("Unknown tab")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("Missing parent")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("Duplicate parent")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("Invalid min-parents")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("Invalid min-objectives")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("Unknown trigger")));
        assertTrue(messages.stream().anyMatch(m -> m.contains("Cyclic parents")));

        ValidationException ex = assertThrows(ValidationException.class,
                () -> AdvancementValidator.validate(List.of(pack), "vanilla:block_break"::equals));
        assertEquals(outcome.errors().size(), ex.diagnostics().size());
    }

    @Test
    void groupDefinitionsExpandsConditionsAndRewardsAndDetectsCycles() {
        var groups = new GroupDefinitions(
                Map.of(
                        "base", "{level} >= 10",
                        "vip", Map.of("all", List.of("group:base", "{vip} == true")),
                        "cyc_a", "group:cyc_b",
                        "cyc_b", Map.of("group", "cyc_a")
                ),
                Map.of(
                        "starter", List.of("ping: a", "ping: b"),
                        "bundle", List.of("reward_group: starter", Map.of("reward-group", "extra")),
                        "extra", List.of("ping: c"),
                        "rcyc_a", List.of("group: rcyc_b"),
                        "rcyc_b", List.of("reward_group: rcyc_a")
                )
        );

        Object expandedCond = groups.expandCondition(List.of("group:vip", Map.of("group", "base")));
        var compiled = com.aether.action.ActionRegistry.createDefault().compileCondition(expandedCond);
        assertTrue(compiled.test(EvalContext.of(null, null, Map.of("level", "15", "vip", "true"))));
        assertFalse(compiled.test(EvalContext.of(null, null, Map.of("level", "15", "vip", "false"))));
        assertFalse(compiled.test(EvalContext.of(null, null, Map.of("level", "5", "vip", "true"))));

        var pings = new AtomicInteger();
        var registry = com.aether.action.ActionRegistry.createDefault();
        registry.register(com.aether.action.ActionType.custom(com.aether.action.ActionKeys.of("test", "ping"), _ -> _ -> {
            pings.incrementAndGet();
            return ActionResult.CONTINUE;
        }));
        var expandedRewards = groups.expandActions(List.of("reward_group: bundle", "ping: d"));
        var plan = registry.compilePlan(com.aether.action.ReactionSpec.parseObject(expandedRewards));
        plan.execute(EvalContext.of(null, null));
        assertEquals(4, pings.get());

        assertThrows(IllegalArgumentException.class, () -> groups.expandCondition("group:cyc_a"));
        assertThrows(IllegalArgumentException.class, () -> groups.expandCondition("group:unknown"));
        assertThrows(IllegalArgumentException.class, () -> groups.expandActions("reward_group: rcyc_a"));
        assertThrows(IllegalArgumentException.class, () -> groups.expandActions("group: unknown_reward"));
    }

    @Test
    void loaderParsesSubmitCurrencyFlatAmountNewFieldsGroupsAndMultiFileErrors(@TempDir Path dir) throws Exception {
        var registry = com.aether.action.ActionRegistry.createDefault();
        var groups = new GroupDefinitions(
                Map.of("ready", "{ready} == true"),
                Map.of("bonus", List.of("tell: ok"))
        );
        var loader = new DeclarativeAdvancementLoader(registry);

        String yaml = """
                tab:
                  id: economy
                  title: "Economy"
                  default-scope: island
                nodes:
                  pay_tax:
                    title: "Pay Tax"
                    enabled: false
                    requirements: "group:ready"
                    on-deny: ["reward_group: bonus"]
                    leave-policy: reset-if-incomplete
                    disband-policy: keep
                    track-contributions: true
                    min-contribution: 25
                    min-online-ratio: 0.5
                    claim-policy: contributed-min
                    atomic-submit: true
                    objectives:
                      - trigger: interactive:submit_currency
                        currency: coins
                        amount: 150.5
                      - trigger: interactive:nearby_scan
                        radius: 8
                        blocks:
                          minecraft:composter: 2
                    rewards:
                      - "reward_group: bonus"
                """;
        var pack = loader.read(new StringReader(yaml), "sky", DeclarativeAdvancementLoader.Settings.DEFAULT, groups);
        assertEquals(1, pack.tabs().size());
        assertEquals("aether:adv_tab/sky/economy", pack.tabs().getFirst().rootPacketId());
        assertEquals("tab:sky:economy", pack.tabs().getFirst().claimKey());
        assertEquals(1, pack.nodes().size());
        var node = pack.nodes().getFirst();
        assertFalse(node.enabled());
        assertEquals(MemberLeavePolicy.RESET_IF_INCOMPLETE, node.leavePolicy());
        assertEquals(TeamDisbandPolicy.KEEP, node.disbandPolicy());
        assertTrue(node.trackContributions());
        assertEquals(25.0, node.minContribution());
        assertEquals(0.5, node.minOnlineRatio());
        assertEquals(ClaimPolicy.CONTRIBUTED_MIN, node.claimPolicy());
        assertTrue(node.atomicSubmit());
        assertFalse(node.onDeny().isEmpty());
        assertEquals(InteractiveTriggerChannel.SUBMIT_CURRENCY, node.objectives().get(0).triggerId());
        assertEquals(150.5, node.objectives().get(0).target());
        assertEquals("coins", node.objectives().get(0).params().get("currency"));
        assertEquals("sky:pay_tax/0", node.objectiveId(0));
        assertEquals(151.5, node.totalTarget());

        // Multi-file directoryDetailed collects ALL errors across ALL files
        Path tabsDir = dir.resolve("tabs");
        Files.createDirectories(tabsDir);
        Files.writeString(tabsDir.resolve("bad1.yml"), """
                tab:
                  id: tab1
                nodes:
                  n1:
                    objective:
                      trigger: interactive:submit_currency
                      amount: -5
                  n2:
                    objective:
                      trigger: interactive:submit_item
                      amount: 10
                """, StandardCharsets.UTF_8);
        Files.writeString(tabsDir.resolve("bad2.yml"), """
                tab:
                  id: tab2
                nodes:
                  n3:
                    pos: [1, 2, 3]
                    objective:
                      trigger: vanilla:block_break
                """, StandardCharsets.UTF_8);
        var loadResult = loader.directoryDetailed(dir, "sky", DeclarativeAdvancementLoader.Settings.DEFAULT, groups);
        assertTrue(loadResult.hasErrors());
        assertEquals(3, loadResult.errors().size(), () -> "Got: " + loadResult.errors());

        // Export JSON Schema and verify new fields exist
        Path schemaFile = AdvancementSchemaExporter.export(dir);
        String schema = Files.readString(schemaFile, StandardCharsets.UTF_8);
        assertTrue(schema.contains("\"on-deny\""));
        assertTrue(schema.contains("\"leave-policy\""));
        assertTrue(schema.contains("\"disband-policy\""));
        assertTrue(schema.contains("\"atomic-submit\""));
        assertTrue(schema.contains("\"contributed-min\""));
        assertTrue(schema.contains("\"stringListOrCountMap\""));
    }

    @Test
    void dispatchIndexUsesInvertedMaterialAndEntityArraysAndPreservesWildcards() {
        var reg = com.aether.action.ActionRegistry.createDefault();
        var tab = new AdvancementTabDef("t:tab", "t", "Tab", "book", "stone", 0, false,
                ScopeType.PLAYER, Visibility.ALWAYS, new Position(1, 1), "", true, "",
                ConditionExpr.ALWAYS_TRUE, ReactionPlan.EMPTY);
        var stoneObj = new ObjectiveSpec("vanilla:block_break",
                TriggerFilterCompiler.compile(reg, null, Map.of("blocks", List.of("minecraft:stone"))),
                1, ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT);
        var diamondObj = new ObjectiveSpec("vanilla:block_break",
                TriggerFilterCompiler.compile(reg, null, Map.of("blocks", List.of("minecraft:diamond_ore"))),
                1, ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT);
        var wildObj = new ObjectiveSpec("vanilla:block_break",
                TriggerFilterCompiler.compile(reg, null, Map.of()),
                1, ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT);
        var zombieObj = new ObjectiveSpec("vanilla:entity_kill",
                TriggerFilterCompiler.compile(reg, null, Map.of("entities", List.of("minecraft:zombie"))),
                1, ObjectiveMode.INCREMENTAL, Map.of(), AntiAbusePolicy.DEFAULT);

        var nStone = makeNode("t:stone", stoneObj);
        var nDiamond = makeNode("t:diamond", diamondObj);
        var nWild = makeNode("t:wild", wildObj);
        var nZombie = makeNode("t:zombie", zombieObj);

        var catalog = AdvancementValidator.validate(
                List.of(new AdvancementPack(List.of(tab), List.of(nStone, nDiamond, nWild, nZombie), List.of())),
                _ -> true);

        var breakIndex = catalog.dispatchIndex("vanilla:block_break");
        assertTrue(breakIndex.hasMaterialIndex());
        var stoneCandidates = breakIndex.candidates(TriggerSignal.of("vanilla:block_break", null, Map.of("block", "minecraft:stone"), 1));
        assertEquals(Set.of("t:stone", "t:wild"),
                Set.of(stoneCandidates[0].node().id(), stoneCandidates[1].node().id()));
        assertEquals(2, stoneCandidates.length);

        var dirtCandidates = breakIndex.candidates(TriggerSignal.of("vanilla:block_break", null, Map.of("block", "minecraft:dirt"), 1));
        assertEquals(1, dirtCandidates.length);
        assertEquals("t:wild", dirtCandidates[0].node().id());

        var killIndex = catalog.dispatchIndex("vanilla:entity_kill");
        assertTrue(killIndex.hasEntityIndex());
        assertEquals(1, killIndex.forEntity(EntityType.ZOMBIE).length);
        assertEquals(0, killIndex.forEntity(EntityType.SKELETON).length);
    }

    private static AdvancementNodeDef makeNode(String id, ObjectiveSpec obj) {
        return new AdvancementNodeDef(id, "t", "t:tab", Set.of(), List.of(), id, "", "book",
                AdvancementFrame.TASK, Visibility.ALWAYS, false, "", null, 1, ScopeType.PLAYER,
                SoloPolicy.LOCKED, RewardScope.PER_PLAYER, ClaimMode.AUTO, "claim_box",
                ClaimPolicy.ANY_MEMBER, false, false, List.of(obj), ReactionPlan.EMPTY, ReactionPlan.EMPTY);
    }
}
