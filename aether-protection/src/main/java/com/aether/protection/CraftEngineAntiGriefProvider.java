package com.aether.protection;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Zero-hard-dependency {@link ProtectionProvider} delegating to CraftEngine's {@code AntiGriefLib}.
 * Degrades cleanly to no-op ({@link ProviderDecision#ABSTAIN}) when CraftEngine is absent or disabled.
 */
public final class CraftEngineAntiGriefProvider implements ProtectionProvider {

    private static volatile @Nullable Handles cachedHandles;
    private static volatile boolean lookupAttempted;

    @Override
    public String name() {
        return "CraftEngine";
    }

    public static void invalidateCache() {
        cachedHandles = null;
        lookupAttempted = false;
    }

    public boolean hasProviders() {
        Handles handles = resolveHandles();
        if (handles == null) {
            return false;
        }
        try {
            Object provider = handles.antiGriefProviderMethod.invoke(handles.craftEngineInstance);
            if (provider == null) {
                return false;
            }
            Object[] providers = (Object[]) handles.providersMethod.invoke(provider);
            return providers != null && providers.length > 0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public boolean testPlace(@Nullable Player player, @Nullable Location location) {
        return testFlag(player, location, FlagKind.PLACE);
    }

    public boolean testBreak(@Nullable Player player, @Nullable Location location) {
        return testFlag(player, location, FlagKind.BREAK);
    }

    public boolean testOpenContainer(@Nullable Player player, @Nullable Location location) {
        return testFlag(player, location, FlagKind.OPEN_CONTAINER);
    }

    @Override
    public boolean canPlace(Player player, Location location) {
        return testPlace(player, location);
    }

    @Override
    public boolean canBreak(Player player, Location location) {
        return testBreak(player, location);
    }

    @Override
    public boolean canOpenContainer(Player player, Location location) {
        return testOpenContainer(player, location);
    }

    private boolean testFlag(@Nullable Player player, @Nullable Location location, FlagKind kind) {
        if (player == null || location == null || location.getWorld() == null) {
            return false;
        }
        if (Bukkit.getServer() == null || !Bukkit.getPluginManager().isPluginEnabled("CraftEngine")) {
            return true;
        }
        Handles handles = resolveHandles();
        if (handles == null) {
            return true;
        }
        Object flag = switch (kind) {
            case PLACE -> handles.placeFlag;
            case BREAK -> handles.breakFlag;
            case OPEN_CONTAINER -> handles.openContainerFlag;
        };
        if (flag == null) {
            return true;
        }
        try {
            Object provider = handles.antiGriefProviderMethod.invoke(handles.craftEngineInstance);
            if (provider == null) {
                return true;
            }
            Object result = handles.testMethod.invoke(provider, player, flag, location);
            return !(result instanceof Boolean b) || b;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static @Nullable Handles resolveHandles() {
        if (Bukkit.getServer() == null || !Bukkit.getPluginManager().isPluginEnabled("CraftEngine")) {
            return null;
        }
        Handles current = cachedHandles;
        if (current != null) {
            return current;
        }
        if (lookupAttempted) {
            return null;
        }
        lookupAttempted = true;
        try {
            Class<?> bukkitCeClass = Class.forName("net.momirealms.craftengine.bukkit.plugin.BukkitCraftEngine");
            Method instanceMethod = bukkitCeClass.getMethod("instance");
            Object instance = instanceMethod.invoke(null);
            if (instance == null) {
                lookupAttempted = false;
                return null;
            }
            Method antiGriefProviderMethod = instance.getClass().getMethod("antiGriefProvider");
            Class<?> providerClass = antiGriefProviderMethod.getReturnType();
            Method providersMethod = providerClass.getMethod("providers");

            Class<?> flagClass = Class.forName("net.momirealms.craftengine.libraries.antigrieflib.Flag");
            Field placeField = flagClass.getField("PLACE");
            Field breakField = flagClass.getField("BREAK");
            Field openField = flagClass.getField("OPEN_CONTAINER");
            Method testMethod = findTestMethod(providerClass, flagClass);
            if (testMethod == null) {
                return null;
            }

            Handles resolved = new Handles(
                    instance,
                    antiGriefProviderMethod,
                    providersMethod,
                    testMethod,
                    placeField.get(null),
                    breakField.get(null),
                    openField.get(null)
            );
            cachedHandles = resolved;
            return resolved;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static @Nullable Method findTestMethod(Class<?> providerClass, Class<?> flagClass) {
        try {
            return providerClass.getMethod("test", Object.class, flagClass, Object.class);
        } catch (NoSuchMethodException ignored) {
        }
        for (Method m : providerClass.getMethods()) {
            if (!"test".equals(m.getName()) || m.getParameterCount() != 3) {
                continue;
            }
            Class<?>[] params = m.getParameterTypes();
            if (params[1].isAssignableFrom(flagClass)) {
                return m;
            }
        }
        return null;
    }

    private enum FlagKind {
        PLACE,
        BREAK,
        OPEN_CONTAINER
    }

    private record Handles(
            Object craftEngineInstance,
            Method antiGriefProviderMethod,
            Method providersMethod,
            Method testMethod,
            Object placeFlag,
            Object breakFlag,
            Object openContainerFlag
    ) {
    }
}
