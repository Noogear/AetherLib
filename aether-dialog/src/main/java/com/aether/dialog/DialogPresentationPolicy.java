package com.aether.dialog;

import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

@FunctionalInterface
public interface DialogPresentationPolicy {
    DialogPresentationPolicy JAVA = player -> Capability.JAVA;

    enum Capability { JAVA, JAVA_WITHOUT_PACK, BEDROCK }

    Capability capability(Player player);

    static DialogPresentationPolicy detect(Plugin owner, Predicate<Player> hasPack) {
        AtomicReference<Predicate<UUID>> cached = new AtomicReference<>();
        return player -> {
            Predicate<UUID> isBedrock = cached.get();
            if (isBedrock == null) {
                var plugin = owner.getServer().getPluginManager().getPlugin("floodgate");
                if (plugin != null && plugin.isEnabled()) {
                    try {
                        Class<?> api = Class.forName("org.geysermc.floodgate.api.FloodgateApi", true, plugin.getClass().getClassLoader());
                        var lookup = MethodHandles.publicLookup();
                        Object instance = lookup.findStatic(api, "getInstance", MethodType.methodType(api)).invoke();
                        MethodHandle check = lookup.findVirtual(api, "isFloodgatePlayer",
                                MethodType.methodType(boolean.class, UUID.class)).bindTo(instance);
                        isBedrock = id -> {
                            try {
                                return (boolean) check.invokeExact(id);
                            } catch (Throwable ignored) {
                                return false;
                            }
                        };
                        cached.compareAndSet(null, isBedrock);
                    } catch (Throwable unavailable) {
                        owner.getLogger().fine("Floodgate dialog capability unavailable: " + unavailable.getMessage());
                        isBedrock = _ -> false;
                        cached.compareAndSet(null, isBedrock);
                    }
                } else {
                    isBedrock = _ -> false;
                }
            }
            return isBedrock.test(player.getUniqueId()) ? Capability.BEDROCK
                    : hasPack.test(player) ? Capability.JAVA : Capability.JAVA_WITHOUT_PACK;
        };
    }
}
