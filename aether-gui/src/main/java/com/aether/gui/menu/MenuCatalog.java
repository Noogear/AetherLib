package com.aether.gui.menu;

import com.aether.registry.RegistrationHandle;
import com.aether.registry.TypeRegistry;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * {@link TypeRegistry}-backed catalog of compiled declarative menus supporting deterministic
 * hot-reload replacement, snapshots, and unregistration.
 */
final class MenuCatalog {

    private final TypeRegistry<CompiledMenu> registry = new TypeRegistry<>();
    private final ConcurrentHashMap<String, RegistrationHandle> activeHandles = new ConcurrentHashMap<>();

    void put(String id, CompiledMenu compiled) {
        String norm = id.trim().toLowerCase(Locale.ROOT);
        RegistrationHandle next = registry.register(norm, compiled);
        RegistrationHandle prev = activeHandles.put(norm, next);
        if (prev != null) {
            prev.close();
        }
    }

    @Nullable CompiledMenu get(@Nullable String id) {
        return registry.find(id).orElse(null);
    }

    boolean remove(@Nullable String id) {
        if (id == null || id.isBlank()) return false;
        String norm = id.trim().toLowerCase(Locale.ROOT);
        RegistrationHandle handle = activeHandles.remove(norm);
        if (handle != null) {
            handle.close();
            return true;
        }
        return false;
    }

    Collection<CompiledMenu> values() {
        return registry.values();
    }

    Map<String, CompiledMenu> snapshot() {
        return registry.asMap();
    }

    Set<String> ids() {
        return registry.primaryKeys();
    }

    void clear() {
        activeHandles.clear();
        registry.clear();
    }
}
