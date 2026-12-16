package com.aether.trigger.meta;

import com.aether.economy.ledger.EconomyLedgerService;
import com.aether.item.CustomItemProvider;
import com.aether.item.CustomItemRegistry;
import com.aether.runtime.hub.AetherServices;
import com.aether.trigger.TriggerService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class StudioManifestExporter {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private StudioManifestExporter() {}

    public static Path export(
            Plugin host,
            Path root,
            TriggerService triggers,
            StudioManifestContributor... contributors
    ) throws IOException {
        Objects.requireNonNull(host, "host");
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(triggers, "triggers");

        var savedList = new ArrayList<Map<String, Object>>();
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
        };

        if (contributors != null) {
            for (var contributor : contributors) {
                if (contributor != null) contributor.contribute(builder);
            }
        }

        var namespaces = CustomItemRegistry.providers().stream()
                .filter(CustomItemProvider::isAvailable)
                .map(CustomItemProvider::namespace)
                .sorted()
                .toList();

        var currencies = collectCurrencies();
        var worlds = Bukkit.getServer() == null
                ? List.<String>of()
                : Bukkit.getWorlds().stream().map(World::getName).sorted().toList();

        String pluginName = host.getName();
        String version = host.getPluginMeta() != null ? host.getPluginMeta().getVersion() : "";
        Map<String, Object> manifest = StudioManifestJson.buildManifest(
                pluginName,
                version,
                triggers.bus().triggerTypes(),
                triggers.actions().registry().actions(),
                triggers.actions().registry().conditions(),
                triggers.variables().describedVariables(),
                savedList,
                namespaces,
                currencies,
                worlds,
                extras
        );
        return StudioManifestJson.writeManifest(root, manifest);
    }

    private static Map<String, Object> summarizeItem(String id, ItemStack stack) {
        var entry = new LinkedHashMap<String, Object>();
        entry.put("id", id);
        entry.put("spec", "saved:" + id);
        entry.put("material", stack.getType().name());
        ItemMeta meta = stack.hasItemMeta() ? stack.getItemMeta() : null;
        if (meta != null) {
            Component name = meta.displayName();
            if (name != null) entry.put("displayName", PLAIN.serialize(name));
            List<Component> lore = meta.lore();
            if (lore != null && !lore.isEmpty()) {
                entry.put("lore", lore.stream().map(PLAIN::serialize).toList());
            }
        }
        return entry;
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
