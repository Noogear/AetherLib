package com.aether.trigger.bus;

import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Locale;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntPredicate;
import java.util.function.ToIntFunction;

/**
 * {@link MethodHandle}-based dynamic binder for third-party Bukkit events.
 * Resolves zero-arg player/target/damage getters once at bind time and hops onto the player's
 * Folia entity region thread automatically whenever an event fires off-region or asynchronously.
 */
public final class DynamicEventMapper {

    public record MappingSpec(
            String alias,
            String eventClassName,
            String playerGetter,
            @Nullable String targetGetter,
            @Nullable String damageGetter,
            EventPriority priority,
            boolean ignoreCancelled
    ) {
        public MappingSpec {
            alias = Objects.requireNonNull(alias, "alias").trim().toLowerCase(Locale.ROOT).replace('-', '_');
            eventClassName = Objects.requireNonNull(eventClassName, "eventClassName").trim();
            playerGetter = Objects.requireNonNull(playerGetter, "playerGetter").trim();
            priority = priority != null ? priority : EventPriority.NORMAL;
        }
    }

    @FunctionalInterface
    public interface EventRegistrar {
        <E extends Event> void register(Class<E> eventClass, EventPriority priority, boolean ignoreCancelled, Consumer<E> handler);
    }

    @FunctionalInterface
    public interface MappedEventSink {
        void onMappedEvent(String alias, int slot, Player player, @Nullable Entity target, double damage, Event rawEvent);
    }

    private static final MethodType EVENT_GETTER_TYPE = MethodType.methodType(Object.class, Event.class);

    private final @Nullable Plugin plugin;
    private final ClassLoader classLoader;
    private final Logger logger;

    public DynamicEventMapper(Plugin plugin, Logger logger) {
        this(Objects.requireNonNull(plugin, "plugin"), plugin.getClass().getClassLoader(), logger);
    }

    public DynamicEventMapper(@Nullable Plugin plugin, ClassLoader classLoader, Logger logger) {
        this.plugin = plugin;
        this.classLoader = Objects.requireNonNull(classLoader, "classLoader");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /**
     * Binds all {@code specs} whose resolved slot via {@code slotResolver} is {@code >= 0}.
     * Returns the count of successfully bound event mappings.
     */
    public int bindAll(
            Collection<MappingSpec> specs,
            ToIntFunction<String> slotResolver,
            EventRegistrar registrar,
            @Nullable IntPredicate demandCheck,
            MappedEventSink sink
    ) {
        if (specs.isEmpty()) return 0;
        int bound = 0;
        for (MappingSpec spec : specs) {
            int slot = slotResolver.applyAsInt(spec.alias());
            if (slot < 0) continue;
            BooleanSupplier gate = demandCheck != null ? () -> demandCheck.test(slot) : null;
            if (bind(spec, slot, registrar, gate, sink)) {
                bound++;
            }
        }
        return bound;
    }

    /**
     * Resolves {@code spec}'s event class and getters and registers a handler via {@code registrar}.
     * Returns {@code false} if the event class is absent (optional plugin not installed) or invalid.
     */
    public boolean bind(
            MappingSpec spec,
            int slot,
            EventRegistrar registrar,
            @Nullable BooleanSupplier demandCheck,
            MappedEventSink sink
    ) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(registrar, "registrar");
        Objects.requireNonNull(sink, "sink");
        try {
            Class<?> rawClass = Class.forName(spec.eventClassName(), false, classLoader);
            if (!Event.class.isAssignableFrom(rawClass)) {
                logger.warn("event-mapping '{}': {} is not a Bukkit Event", spec.alias(), spec.eventClassName());
                return false;
            }
            @SuppressWarnings("unchecked")
            Class<? extends Event> eventClass = (Class<? extends Event>) rawClass;
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();
            MethodHandle playerHandle = resolveZeroArg(lookup, eventClass, spec.playerGetter());
            if (playerHandle == null) {
                logger.warn("event-mapping '{}': player getter '{}()' not found on {}",
                        spec.alias(), spec.playerGetter(), spec.eventClassName());
                return false;
            }
            MethodHandle targetHandle = spec.targetGetter() != null
                    ? resolveZeroArg(lookup, eventClass, spec.targetGetter()) : null;
            MethodHandle damageHandle = spec.damageGetter() != null
                    ? resolveZeroArg(lookup, eventClass, spec.damageGetter()) : null;

            Consumer<Event> handler = event -> {
                if (demandCheck != null && !demandCheck.getAsBoolean()) return;
                try {
                    Object pObj = playerHandle.invokeExact(event);
                    if (!(pObj instanceof Player player)) return;
                    Entity target = null;
                    if (targetHandle != null && targetHandle.invokeExact(event) instanceof Entity ent) {
                        target = ent;
                    }
                    double dmg = 0.0;
                    if (damageHandle != null && damageHandle.invokeExact(event) instanceof Number num) {
                        dmg = num.doubleValue();
                    }
                    if (!event.isAsynchronous() && (plugin == null || Bukkit.getServer() == null || Bukkit.isOwnedByCurrentRegion(player))) {
                        sink.onMappedEvent(spec.alias(), slot, player, target, dmg, event);
                    } else if (plugin != null) {
                        Entity finalTarget = target;
                        double finalDmg = dmg;
                        player.getScheduler().execute(plugin, () -> {
                            if (player.isOnline()) {
                                sink.onMappedEvent(spec.alias(), slot, player, finalTarget, finalDmg, event);
                            }
                        }, null, 1L);
                    }
                } catch (Throwable t) {
                    logger.error("Error invoking mapped event '{}'", spec.alias(), t);
                }
            };
            @SuppressWarnings("unchecked")
            Consumer<Event> typed = handler;
            registerUnchecked(registrar, eventClass, spec.priority(), spec.ignoreCancelled(), typed);
            return true;
        } catch (ClassNotFoundException ignored) {
            logger.debug("event-mapping '{}': class {} not present (optional plugin absent)",
                    spec.alias(), spec.eventClassName());
            return false;
        }
    }

    /**
     * Convenience helper registering a single mapped event directly with Bukkit's {@code PluginManager}.
     * Returns the dummy {@link Listener} handle for later unregistration, or {@code null} if not bound.
     */
    public @Nullable Listener bindDirect(MappingSpec spec, int slot, MappedEventSink sink) {
        if (plugin == null || Bukkit.getServer() == null) return null;
        Listener[] handle = {null};
        boolean ok = bind(spec, slot, new EventRegistrar() {
            @Override
            public <E extends Event> void register(Class<E> eventClass, EventPriority priority, boolean ignoreCancelled, Consumer<E> handler) {
                Listener listener = new Listener() {};
                plugin.getServer().getPluginManager().registerEvent(
                        eventClass, listener, priority,
                        (_, event) -> {
                            if (eventClass.isInstance(event)) {
                                handler.accept(eventClass.cast(event));
                            }
                        },
                        plugin, ignoreCancelled
                );
                handle[0] = listener;
            }
        }, null, sink);
        return ok ? handle[0] : null;
    }

    @SuppressWarnings("unchecked")
    private static <E extends Event> void registerUnchecked(
            EventRegistrar registrar,
            Class<E> eventClass,
            EventPriority priority,
            boolean ignoreCancelled,
            Consumer<Event> handler
    ) {
        registrar.register(eventClass, priority, ignoreCancelled, (Consumer<E>) handler);
    }

    private static @Nullable MethodHandle resolveZeroArg(MethodHandles.Lookup lookup, Class<?> cls, String name) {
        try {
            Method m = cls.getMethod(name);
            return lookup.unreflect(m).asType(EVENT_GETTER_TYPE);
        } catch (ReflectiveOperationException ex) {
            return null;
        }
    }
}
