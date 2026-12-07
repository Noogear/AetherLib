package com.aether.command.help;

import com.aether.command.spi.CommandMessages;
import com.aether.command.spi.PermissionChecker;
import com.aether.text.TagArgs;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/**
 * Permission-filtered, category-aware interactive MiniMessage paginated help renderer.
 */
public final class HelpRenderer {

    public record HelpPage(
            int page,
            int totalPages,
            int totalEntries,
            List<CommandMeta> entries
    ) {
        public HelpPage {
            entries = List.copyOf(entries);
        }
    }

    public static final Comparator<CommandMeta> ENTRY_ORDER =
            Comparator.comparing(CommandMeta::category).thenComparing(CommandMeta::literal);

    private HelpRenderer() {
    }

    public static HelpPage paginate(
            List<CommandMeta> allMetas,
            @Nullable CommandSender viewer,
            PermissionChecker permissions,
            int page,
            int pageSize,
            @Nullable String categoryFilter
    ) {
        String normCat = (categoryFilter == null || categoryFilter.isBlank())
                ? null : categoryFilter.trim().toLowerCase(Locale.ROOT);
        List<CommandMeta> filtered = new ArrayList<>(allMetas.size());
        var permissionResults = new HashMap<String, Boolean>();
        for (CommandMeta meta : allMetas) {
            if (normCat != null && !normCat.equals(meta.category())) {
                continue;
            }
            if (viewer != null && !meta.permissions().isEmpty() && meta.permissions().stream().noneMatch(permission ->
                    permissionResults.computeIfAbsent(permission, node -> permissions.hasPermission(viewer, node)))) {
                continue;
            }
            filtered.add(meta);
        }
        int safeSize = Math.max(1, pageSize);
        int totalPages = Math.max(1, Math.ceilDiv(filtered.size(), safeSize));
        int safePage = Math.max(1, Math.min(page, totalPages));
        int from = (safePage - 1) * safeSize;
        int to = from + Math.min(filtered.size() - from, safeSize);
        List<CommandMeta> slice = from < filtered.size() ? filtered.subList(from, to) : List.of();
        return new HelpPage(safePage, totalPages, filtered.size(), slice);
    }

    public static void renderTo(
            CommandSender sender,
            String rootLabel,
            String helpPath,
            HelpPage hp,
            @Nullable String categoryFilter,
            CommandMessages messages,
            List<ClickEvent> navigation
    ) {
        Locale locale = messages.resolveLocale(sender);
        sender.sendMessage(messages.render(locale, CommandMessages.KEY_HELP_HEADER, TagArgs.of(
                "root", rootLabel,
                "page", hp.page(),
                "total_pages", hp.totalPages(),
                "total", hp.totalEntries()
        )));
        if (hp.entries().isEmpty()) {
            sender.sendMessage(messages.render(locale, CommandMessages.KEY_HELP_EMPTY, TagArgs.of("root", rootLabel)));
            return;
        }
        var rootArgs = TagArgs.of("root", rootLabel);
        var categories = new HashMap<String, Component>();
        for (CommandMeta entry : hp.entries()) {
            Component category = categories.computeIfAbsent(entry.category(), name -> {
                Component translated = messages.renderIfPresent(locale, "aether.cmd.category." + name, rootArgs);
                return translated != null ? translated : Component.text(name);
            });
            String descriptionKey = entry.descriptionKey();
            Component descComp = category;
            if (!descriptionKey.isBlank()) {
                descComp = messages.renderIfPresent(locale, descriptionKey, rootArgs);
                if (descComp == null) {
                    descComp = Component.text(descriptionKey);
                }
            }
            sender.sendMessage(messages.render(locale, CommandMessages.KEY_HELP_ENTRY, TagArgs.of(
                    "root", rootLabel,
                    "literal", entry.literal(),
                    "usage", entry.usage(),
                    "category", category,
                    "desc", descComp
            )));
        }
        if (hp.totalPages() > 1) {
            String catSuffix = (categoryFilter != null && !categoryFilter.isBlank()) ? " " + categoryFilter.trim() : "";
            Component footer = Component.empty();
            if (hp.page() > 1) {
                Component previous = messages.render(locale, CommandMessages.KEY_HELP_PREV, TagArgs.of(
                        "root", rootLabel, "help_path", helpPath, "prev_page", hp.page() - 1, "cat_suffix", catSuffix
                ));
                footer = footer.append(navigation.isEmpty() ? previous : replaceNavigation(previous, navigation.getFirst()));
            }
            if (hp.page() > 1 && hp.page() < hp.totalPages()) {
                footer = footer.append(Component.text("  "));
            }
            if (hp.page() < hp.totalPages()) {
                Component next = messages.render(locale, CommandMessages.KEY_HELP_NEXT, TagArgs.of(
                        "root", rootLabel, "help_path", helpPath, "next_page", hp.page() + 1, "cat_suffix", catSuffix
                ));
                footer = footer.append(navigation.isEmpty() ? next : replaceNavigation(next, navigation.getLast()));
            }
            sender.sendMessage(footer);
        }
    }
    private static Component replaceNavigation(Component component, ClickEvent click) {
        if (!component.children().isEmpty()) {
            component = component.children(component.children().stream().map(child -> replaceNavigation(child, click)).toList());
        }
        return component.clickEvent(click);
    }
}
