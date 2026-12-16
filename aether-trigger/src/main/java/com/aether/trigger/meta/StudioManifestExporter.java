package com.aether.trigger.meta;

import com.aether.action.ActionRegistry;
import org.jetbrains.annotations.Nullable;
import com.aether.dialog.DialogSchemaRegistry;
import com.aether.dialog.canvas.CanvasModule;
import com.aether.economy.ledger.EconomyLedgerService;
import com.aether.item.CustomItemProvider;
import com.aether.item.CustomItemRegistry;
import com.aether.item.ItemComponents;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.hub.AetherServices;
import com.aether.trigger.TriggerService;
import io.papermc.paper.datacomponent.item.CustomModelData;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

public final class StudioManifestExporter {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static final MiniMessage MINI = MiniMessage.miniMessage();

    private StudioManifestExporter() {}

    public static Path export(
            Plugin host,
            Path root,
            TriggerService triggers,
            StudioManifestContributor... contributors
    ) throws IOException {
        return export(host, root, triggers, triggers.actions().registry(), contributors);
    }

    public static Path export(Plugin host, Path root, @Nullable TriggerService triggers,
                              @Nullable ActionRegistry registry, StudioManifestContributor... contributors)
            throws IOException {
        if (registry == null && triggers != null) registry = triggers.actions().registry();
        Objects.requireNonNull(host, "host");
        Objects.requireNonNull(root, "root");

        var savedList = new ArrayList<Map<String, Object>>();
        var dialogIds = new TreeSet<String>();
        var menuIds = new TreeSet<String>();
        var dialogActions = new TreeSet<String>();
        var canvasGlyphs = new TreeSet<String>();
        var schemas = new LinkedHashMap<String, Object>();
        var extras = new LinkedHashMap<String, Object>();

        var builder = new StudioManifestContributor.Builder() {
            @Override
            public void addSavedItem(String id, ItemStack stack) {
                if (id != null && !id.isBlank() && stack != null) {
                    savedList.add(summarizeItem(id, stack));
                }
            }

            @Override
            public void putExtra(String key, Object value) {
                if (key != null && !key.isBlank() && value != null) {
                    extras.put(key, value);
                }
            }

            @Override
            public void addDialogIds(Collection<String> ids) {
                addNonBlank(dialogIds, ids);
            }

            @Override
            public void addMenuIds(Collection<String> ids) {
                addNonBlank(menuIds, ids);
            }

            @Override
            public void addDialogActions(Collection<String> ids) {
                addNonBlank(dialogActions, ids);
            }

            @Override
            public void addCanvasGlyphs(Collection<String> ids) {
                addNonBlank(canvasGlyphs, ids);
            }

            @Override
            public void addConfigSchema(String id, Object schema) {
                if (id != null && !id.isBlank() && schema != null) {
                    schemas.put(id.trim(), schema);
                }
            }
        };

        if (contributors != null) {
            for (var contributor : contributors) {
                if (contributor != null) contributor.contribute(builder);
            }
        }

        collectCanvasGlyphs(host, canvasGlyphs);
        collectDefaultSchemas(schemas);

        var namespaces = CustomItemRegistry.providers().stream()
                .filter(CustomItemProvider::isAvailable)
                .map(CustomItemProvider::namespace)
                .sorted()
                .toList();
        var customItems = CustomItemRegistry.knownItemIdsByNamespace();

        var currencies = collectCurrencies();
        var worlds = Bukkit.getServer() == null
                ? List.<String>of()
                : Bukkit.getWorlds().stream().map(World::getName).sorted().toList();

        String pluginName = host.getName();
        String version = host.getPluginMeta() != null ? host.getPluginMeta().getVersion() : "";
        Map<String, Object> manifest = StudioManifestJson.buildManifest(
                pluginName,
                version,
                triggers == null ? Map.of() : triggers.bus().triggerTypes(),
                registry == null ? Map.of() : registry.actions(),
                registry == null ? Map.of() : registry.conditions(),
                triggers == null ? Map.of() : triggers.variables().describedVariables(),
                savedList,
                namespaces,
                customItems,
                currencies,
                worlds,
                List.copyOf(dialogIds),
                List.copyOf(menuIds),
                List.copyOf(dialogActions),
                List.copyOf(canvasGlyphs),
                schemas,
                extras
        );
        return StudioManifestJson.writeManifest(root, manifest);
    }

    @SuppressWarnings("UnstableApiUsage")
    static Map<String, Object> summarizeItem(String id, ItemStack stack) {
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
        if (itemModel != null) {
            entry.put("itemModel", itemModel.asString());
        }
        Key tooltipStyle = ItemComponents.tooltipStyle(stack);
        if (tooltipStyle != null) {
            entry.put("tooltipStyle", tooltipStyle.asString());
        }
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
            if (!cmdMap.isEmpty()) {
                entry.put("customModelData", cmdMap);
            }
        }
        return entry;
    }

    private static void addNonBlank(TreeSet<String> target, Collection<String> ids) {
        if (ids == null) return;
        for (String id : ids) {
            if (id != null && !id.isBlank()) {
                target.add(id.trim());
            }
        }
    }

    private static void collectCanvasGlyphs(Plugin host, TreeSet<String> out) {
        try {
            CanvasModule canvas = AetherServiceHub.forPlugin(host).findEngine(CanvasModule.class);
            if (canvas != null) {
                addNonBlank(out, canvas.registeredGlyphIds());
            }
        } catch (NoClassDefFoundError | RuntimeException ignored) {
        }
    }

    private static void collectDefaultSchemas(Map<String, Object> schemas) {
        try {
            schemas.putIfAbsent("dialog", DialogSchemaRegistry.defaults().toSchemaMap());
        } catch (NoClassDefFoundError | RuntimeException ignored) {
        }
    }

    private static List<String> collectCurrencies() {
        try {
            EconomyLedgerService ledger = AetherServices.find(EconomyLedgerService.class);
            if (ledger == null || ledger.currencies() == null) return List.of();
            return ledger.currencies().all().stream()
                    .map(spec -> spec.id().key())
                    .sorted()
                    .toList();
        } catch (NoClassDefFoundError | RuntimeException unavailable) {
            return List.of();
        }
    }
}
