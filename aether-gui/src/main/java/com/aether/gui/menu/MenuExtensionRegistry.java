package com.aether.gui.menu;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages priority-sorted dynamic {@link MenuExtensionItem} entries injected into host menus
 * with owner-scoped bulk cleanup.
 */
final class MenuExtensionRegistry {

    private final ConcurrentHashMap<String, List<MenuExtensionItem>> extensions = new ConcurrentHashMap<>();

    AutoCloseable register(String targetMenuId, MenuExtensionItem item) {
        Objects.requireNonNull(targetMenuId, "targetMenuId");
        Objects.requireNonNull(item, "item");
        String normMenu = targetMenuId.trim().toLowerCase(Locale.ROOT);
        extensions.compute(normMenu, (_, existing) -> {
            List<MenuExtensionItem> next = existing != null ? new ArrayList<>(existing) : new ArrayList<>(2);
            next.removeIf(e -> e.id().equals(item.id()));
            next.add(item);
            next.sort(Comparator.comparingInt(MenuExtensionItem::priority).reversed()
                    .thenComparing(MenuExtensionItem::id));
            return List.copyOf(next);
        });
        return () -> extensions.computeIfPresent(normMenu, (_, existing) -> {
            List<MenuExtensionItem> next = new ArrayList<>(existing.size());
            for (MenuExtensionItem e : existing) {
                if (e != item) next.add(e);
            }
            return next.isEmpty() ? null : List.copyOf(next);
        });
    }

    int unregisterByOwner(@Nullable String ownerId) {
        if (ownerId == null || ownerId.isBlank()) return 0;
        int total = 0;
        for (String menuId : List.copyOf(extensions.keySet())) {
            int[] removed = {0};
            extensions.computeIfPresent(menuId, (_, existing) -> {
                List<MenuExtensionItem> next = new ArrayList<>(existing.size());
                for (MenuExtensionItem e : existing) {
                    if (ownerId.equals(e.ownerId())) removed[0]++;
                    else next.add(e);
                }
                return next.isEmpty() ? null : List.copyOf(next);
            });
            total += removed[0];
        }
        return total;
    }

    List<MenuExtensionItem> list(@Nullable String targetMenuId) {
        if (targetMenuId == null || targetMenuId.isBlank()) return List.of();
        return extensions.getOrDefault(targetMenuId.trim().toLowerCase(Locale.ROOT), List.of());
    }

    Optional<MenuExtensionItem> find(@Nullable String targetMenuId, @Nullable String extensionId) {
        if (targetMenuId == null || targetMenuId.isBlank() || extensionId == null || extensionId.isBlank()) {
            return Optional.empty();
        }
        String normExt = extensionId.trim().toLowerCase(Locale.ROOT);
        for (MenuExtensionItem item : list(targetMenuId)) {
            if (item.id().equals(normExt)) return Optional.of(item);
        }
        return Optional.empty();
    }
}
