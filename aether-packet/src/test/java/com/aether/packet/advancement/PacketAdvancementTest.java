package com.aether.packet.advancement;

import com.github.retrooper.packetevents.protocol.advancements.AdvancementType;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PacketAdvancementTest {

    private static AdvancementNodeSpec node(String id, String parent, String title, float x, float y, int done, int req) {
        return AdvancementNodeSpec.builder(id)
                .parent(parent)
                .title(Component.text(title))
                .description(Component.text("desc:" + title))
                .icon(null)
                .frame(parent == null ? AdvancementFrame.TASK : AdvancementFrame.GOAL)
                .position(x, y)
                .showToast(true)
                .progress(done, req)
                .build();
    }

    @Test
    void computesMinimalStructuralAndProgressDiffs() {
        var root = node("test:root", null, "Root", 0f, 0f, 1, 1);
        var child = node("test:child", "test:root", "Child", 1.5f, 0f, 1, 5);
        Map<String, AdvancementNodeSpec> initial = Map.of(root.id(), root, child.id(), child);

        var first = AdvancementDiff.compute(Map.of(), initial);
        assertEquals(2, first.addedOrUpdated().size());
        assertTrue(first.removedIds().isEmpty());
        assertEquals(2, first.progressUpdates().size());

        // Identical snapshot produces empty diff
        assertTrue(AdvancementDiff.compute(initial, initial).isEmpty());

        // Progress-only change emits zero additions/removals
        var childLv3 = child.withProgress(3, 100L);
        Map<String, AdvancementNodeSpec> progressed = Map.of(root.id(), root, childLv3.id(), childLv3);
        var progDiff = AdvancementDiff.compute(initial, progressed);
        assertTrue(progDiff.addedOrUpdated().isEmpty());
        assertTrue(progDiff.removedIds().isEmpty());
        assertEquals(1, progDiff.progressUpdates().size());
        assertEquals(3, progDiff.progressUpdates().getFirst().completedSteps());

        // Display change removes and re-adds only the changed node
        var childRenamed = node("test:child", "test:root", "Child II", 1.5f, 0f, 3, 5);
        var renameDiff = AdvancementDiff.compute(progressed, Map.of(root.id(), root, childRenamed.id(), childRenamed));
        assertEquals(List.of(childRenamed), renameDiff.addedOrUpdated());
        assertTrue(renameDiff.removedIds().contains("test:child"));
        assertFalse(renameDiff.removedIds().contains("test:root"));

        // Removal drops only missing node
        var removeDiff = AdvancementDiff.compute(progressed, Map.of(root.id(), root));
        assertTrue(removeDiff.addedOrUpdated().isEmpty());
        assertEquals(java.util.Set.of("test:child"), removeDiff.removedIds());
    }

    @Test
    void buildsHolderWithMultiStepCriteriaAndToastSuppression() {
        var child = node("test:skill", "test:root", "Skill", 2f, 1f, 2, 4);

        var silentHolder = PacketAdvancementService.toHolder(child.withShowToast(false));
        assertEquals(new ResourceLocation("test:skill"), silentHolder.getIdentifier());
        var adv = silentHolder.getAdvancement();
        assertEquals(new ResourceLocation("test:root"), adv.getParent());
        assertEquals(AdvancementType.GOAL, adv.getDisplay().getType());
        assertFalse(adv.getDisplay().isShowToast());
        assertEquals(2f, adv.getDisplay().getX());
        assertEquals(1f, adv.getDisplay().getY());
        assertEquals(4, adv.getCriteria().size());
        assertEquals(4, adv.getRequirements().size());

        var progress = PacketAdvancementService.toProgress(child);
        assertEquals(2, progress.getCriteria().size());
        assertNotNull(progress.getCriteria().get("s0").getObtainedTimestamp());
        assertNotNull(progress.getCriteria().get("s1").getObtainedTimestamp());
        assertNull(progress.getCriteria().get("s2"));
        assertNull(progress.getCriteria().get("s3"));

        var loudHolder = PacketAdvancementService.toHolder(child);
        assertTrue(loudHolder.getAdvancement().getDisplay().isShowToast());

        // Identical structural node reuses cached holder and precomputed criteria/requirements lists
        assertSame(loudHolder, PacketAdvancementService.toHolder(child.withProgress(4, 999L)));
        var sibling = node("test:skill_two", "test:root", "Skill Two", 2f, 2f, 0, 4);
        var siblingHolder = PacketAdvancementService.toHolder(sibling);
        assertSame(loudHolder.getAdvancement().getCriteria(), siblingHolder.getAdvancement().getCriteria());
        assertSame(loudHolder.getAdvancement().getRequirements(), siblingHolder.getAdvancement().getRequirements());
    }

    @Test
    void ordersParentsBeforeChildrenEvenWhenInsertedReversed() {
        Map<String, AdvancementNodeSpec> reversed = new LinkedHashMap<>();
        reversed.put("test:leaf", node("test:leaf", "test:mid", "Leaf", 2f, 0f, 0, 1));
        reversed.put("test:mid", node("test:mid", "test:root", "Mid", 1f, 0f, 0, 1));
        reversed.put("test:root", node("test:root", null, "Root", 0f, 0f, 1, 1));

        var ordered = List.copyOf(PacketAdvancementService.topologicalOrder(reversed).keySet());
        assertEquals(List.of("test:root", "test:mid", "test:leaf"), ordered);
    }
}
