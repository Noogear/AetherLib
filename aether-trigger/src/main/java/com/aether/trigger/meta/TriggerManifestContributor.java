package com.aether.trigger.meta;

import com.aether.action.ActionRegistry;
import com.aether.action.ActionType;
import com.aether.action.ConditionType;
import com.aether.economy.ledger.EconomyLedgerService;
import com.aether.item.CustomItemProvider;
import com.aether.item.CustomItemRegistry;
import com.aether.item.ItemComponents;
import com.aether.registry.StudioManifestHub;
import com.aether.runtime.hub.AetherServices;
import com.aether.trigger.TriggerService;
import io.papermc.paper.datacomponent.item.CustomModelData;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Clean {@link StudioManifestHub.ManifestSectionContributor} publishing triggers, actions,
 * conditions, variables, custom item catalogs, and currencies into the unified
 * {@link StudioManifestHub} without cross-module reflection probes.
 */
public final class TriggerManifestContributor implements StudioManifestHub.ManifestSectionContributor {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final boolean ECONOMY_PRESENT = isClassPresent("com.aether.economy.ledger.EconomyLedgerService");

    private final @Nullable TriggerService triggers;
    private final @Nullable ActionRegistry actionRegistry;

    public TriggerManifestContributor(@Nullable TriggerService triggers, @Nullable ActionRegistry actionRegistry) {
        this.triggers = triggers;
        this.actionRegistry = actionRegistry != null ? actionRegistry : (triggers != null ? triggers.actions().registry() : null);
    }

    @Override
    public void contribute(StudioManifestHub.ManifestBuilder builder) {
        Map<String, TriggerType> trigMap = triggers == null ? Map.of() : triggers.bus().triggerTypes();
        Map<String, ActionType> actMap = actionRegistry == null ? Map.of() : actionRegistry.actions();
        Map<String, ConditionType> condMap = actionRegistry == null ? Map.of() : actionRegistry.conditions();

        builder.putSection("triggers", trigMap.values().stream()
                .sorted(Comparator.comparing(TriggerType::idString))
                .map(TriggerType::toManifestMap)
                .toList());
        builder.putSection("actions", actMap.values().stream()
                .sorted(Comparator.comparing(ActionType::name))
                .map(ActionType::toManifestMap)
                .toList());
        builder.putSection("conditions", condMap.values().stream()
                .sorted(Comparator.comparing(ConditionType::name))
                .map(ConditionType::toManifestMap)
                .toList());
        builder.putSection("variables", triggers == null ? Map.of() : triggers.variables().describedVariables());

        List<String> namespaces = CustomItemRegistry.providers().stream()
                .filter(CustomItemProvider::isAvailable)
                .map(CustomItemProvider::namespace)
                .sorted()
                .toList();
        builder.putSection("customItemNamespaces", namespaces);
        builder.putSection("customItems", CustomItemRegistry.knownItemIdsByNamespace());
        builder.putSection("currencies", collectCurrencies());
    }

    @SuppressWarnings("UnstableApiUsage")
    public static Map<String, Object> summarizeItem(String id, ItemStack stack) {
        var entry = new LinkedHashMap<String, Object>();
        entry.put("id", id);
        entry.put("spec", "saved:" + id);
        entry.put("material", stack.getType().name());
        Component name = ItemComponents.displayName(stack);
        if (name != null) {
            entry.put("displayName", PLAIN.serialize(name));
            entry.put("displayNameMini", MINI.serialize(name));
        }
        List<Component> lore = ItemComponents.lore(stack);
        if (!lore.isEmpty()) {
            entry.put("lore", lore.stream().map(PLAIN::serialize).toList());
            entry.put("loreMini", lore.stream().map(MINI::serialize).toList());
        }
        Key itemModel = ItemComponents.itemModel(stack);
        if (itemModel != null) entry.put("itemModel", itemModel.asString());
        Key tooltipStyle = ItemComponents.tooltipStyle(stack);
        if (tooltipStyle != null) entry.put("tooltipStyle", tooltipStyle.asString());
        CustomModelData cmd = ItemComponents.customModelData(stack);
        if (cmd != null) {
            var cmdMap = new LinkedHashMap<String, Object>();
            if (!cmd.floats().isEmpty()) cmdMap.put("floats", cmd.floats());
            if (!cmd.flags().isEmpty()) cmdMap.put("flags", cmd.flags());
            if (!cmd.strings().isEmpty()) cmdMap.put("strings", cmd.strings());
            if (!cmd.colors().isEmpty()) {
                cmdMap.put("colors", cmd.colors().stream()
                        .map(c -> String.format("#%06X", c.asRGB() & 0xFFFFFF))
                        .toList());
            }
            if (!cmdMap.isEmpty()) entry.put("customModelData", cmdMap);
        }
        return entry;
    }

    private static List<String> collectCurrencies() {
        if (!ECONOMY_PRESENT) return List.of();
        EconomyLedgerService ledger = AetherServices.find(EconomyLedgerService.class);
        if (ledger == null || ledger.currencies() == null) return List.of();
        return ledger.currencies().all().stream()
                .map(spec -> spec.id().key())
                .sorted()
                .toList();
    }

    private static boolean isClassPresent(String name) {
        try {
            Class.forName(name, false, TriggerManifestContributor.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError missing) {
            return false;
        }
    }
}
