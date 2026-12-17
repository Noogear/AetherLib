package com.aether.command.argument;

import com.aether.registry.TypeRegistry;
import com.aether.runtime.PaperMaterials;
import com.aether.runtime.PlayerVisibility;
import com.aether.command.RegistrationHandle;
import com.aether.command.annotation.Arg;
import com.aether.command.spi.CommandMessages;
import com.aether.command.spi.DefaultCommandMessages;
import com.aether.text.AetherTagPack;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Central registry of built-in and plugin-registered {@link ArgumentTypeAdapter}s and named
 * {@link SuggestionSource}s.
 */
public final class ArgumentRegistry {

    private static final SuggestionSource ONLINE_PLAYERS = SuggestionSource.direct((ctx, builder) -> {
        if (Bukkit.getServer() != null) {
            var sender = ctx != null ? ctx.sender() : null;
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (PlayerVisibility.canSee(sender, player)) {
                    Suggest.prefix(builder, player.getName());
                }
            }
        }
    });
    private static final ClassValue<ArgumentTypeAdapter<?>> ENUM_ADAPTERS = new ClassValue<>() {
        @Override
        protected ArgumentTypeAdapter<?> computeValue(Class<?> type) {
            return createEnumAdapter(type);
        }
    };
    private static final class MaterialSuggestions {
        static final SuggestionSource SOURCE = SuggestionSource.fixed(loadItems());

        private static List<Suggest.Item> loadItems() {
            if (Bukkit.getServer() != null) {
                var reg = io.papermc.paper.registry.RegistryAccess.registryAccess()
                        .getRegistry(io.papermc.paper.registry.RegistryKey.ITEM);
                List<Suggest.Item> out = new java.util.ArrayList<>();
                reg.forEach(item -> out.add(Suggest.item(item.key().value())));
                return out;
            }
            return Arrays.stream(Material.values())
                    .filter(material -> !material.name().startsWith("LEGACY_"))
                    .map(material -> Suggest.item(material.name().toLowerCase(Locale.ROOT)))
                    .toList();
        }
    }
    private final Map<Class<?>, ArgumentTypeAdapter<?>> adapters = new ConcurrentHashMap<>();
    private final TypeRegistry<SuggestionSource> namedSuggesters = new TypeRegistry<>();

    private final Supplier<CommandMessages> messages;

    public ArgumentRegistry() {
        this(() -> DefaultCommandMessages.INSTANCE);
    }

    public ArgumentRegistry(Supplier<CommandMessages> messages) {
        this.messages = Objects.requireNonNull(messages, "messages");
        registerBuiltins();
    }

    private void registerBuiltins() {
        adapters.put(Boolean.class, ArgumentTypeAdapter.nativeType(BoolArgumentType.bool(), BoolArgumentType::getBool, null));
        adapters.put(boolean.class, adapters.get(Boolean.class));

        register(OfflinePlayer.class, ArgumentTypeAdapter.word(
                OfflinePlayer.class,
                ArgumentRegistry::resolveOfflinePlayer,
                ONLINE_PLAYERS,
                null
        ));

        register(Duration.class, ArgumentTypeAdapter.word(
                Duration.class,
                raw -> {
                    long secs = AetherTagPack.parseDurationSeconds(raw);
                    return secs >= 0L ? Optional.of(Duration.ofSeconds(secs)) : Optional.empty();
                },
                SuggestionSource.staticStrings("10s", "30s", "1m", "5m", "1h", "1d"),
                null
        ));

        register(World.class, ArgumentTypeAdapter.word(World.class,
                raw -> Bukkit.getServer() != null ? Optional.ofNullable(Bukkit.getWorld(raw)) : Optional.empty(),
                null, null));

        register(Material.class, ArgumentTypeAdapter.word(
                Material.class,
                raw -> Optional.ofNullable(PaperMaterials.find(raw)),
                (ctx, remaining) -> MaterialSuggestions.SOURCE.suggest(ctx, remaining),
                null
        ));

        register(Biome.class, ArgumentTypeAdapter.word(Biome.class, ArgumentRegistry::resolveBiome, null, null));
        registerNativePaperTypes();
        namedSuggesters.register("online_players", ONLINE_PLAYERS, "aether-command", TypeRegistry.DEFAULT_PRIORITY, List.of());
    }

    private void registerNativePaperTypes() {
        if (Bukkit.getServer() == null) {
            return;
        }
        try {
            registerPaper(World.class, ArgumentTypes.world());
            registerPaper(Biome.class, ArgumentTypes.resource(RegistryKey.BIOME));
            registerPaper(org.bukkit.enchantments.Enchantment.class, ArgumentTypes.resource(RegistryKey.ENCHANTMENT));
            registerPaper(org.bukkit.entity.EntityType.class, ArgumentTypes.resource(RegistryKey.ENTITY_TYPE));
            registerPaper(org.bukkit.potion.PotionEffectType.class, ArgumentTypes.resource(RegistryKey.MOB_EFFECT));
            registerPaper(org.bukkit.Sound.class, ArgumentTypes.resource(RegistryKey.SOUND_EVENT));
            registerPaper(org.bukkit.inventory.ItemType.class, ArgumentTypes.resource(RegistryKey.ITEM));
            registerPaper(org.bukkit.block.BlockType.class, ArgumentTypes.resource(RegistryKey.BLOCK));
            registerPaper(org.bukkit.inventory.ItemStack.class, ArgumentTypes.itemStack());
            registerPaper(io.papermc.paper.command.brigadier.argument.resolvers.PlayerProfileListResolver.class,
                    ArgumentTypes.playerProfiles());
        } catch (IllegalStateException | NoSuchElementException | LinkageError ignored) {
            // Headless Paper implementations may have no vanilla argument provider.
        }
    }

    private <T> void registerPaper(Class<T> type, com.mojang.brigadier.arguments.ArgumentType<T> argument) {
        register(type, ArgumentTypeAdapter.nativeType(argument, (ctx, name) -> ctx.getArgument(name, type), null));
    }

    public <T> RegistrationHandle register(Class<T> type, ArgumentTypeAdapter<T> adapter) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(adapter, "adapter");
        ArgumentTypeAdapter<T> bound = adapter.withMessages(messages);
        adapters.put(type, bound);
        return () -> adapters.remove(type, bound);
    }

    public <T> AutoCloseable registerWord(
            Class<T> type,
            Function<String, @Nullable T> parser,
            @Nullable SuggestionSource suggester
    ) {
        return register(type, ArgumentTypeAdapter.word(type, raw -> Optional.ofNullable(parser.apply(raw)), suggester, null));
    }

    public RegistrationHandle registerSuggester(String key, SuggestionSource source) {
        return registerSuggester(key, source, "aether-command", TypeRegistry.DEFAULT_PRIORITY);
    }

    public RegistrationHandle registerSuggester(
            String key,
            SuggestionSource source,
            String owner,
            int priority,
            String... aliases
    ) {
        Objects.requireNonNull(source, "source");
        var handle = namedSuggesters.register(key, source, owner, priority, aliases == null ? List.of() : List.of(aliases));
        return handle::close;
    }

    public int unregisterSuggesterOwner(@Nullable String owner) {
        return namedSuggesters.unregisterOwner(owner);
    }

    public TypeRegistry<SuggestionSource> suggesters() {
        return namedSuggesters;
    }

    public @Nullable SuggestionSource suggester(@Nullable String key) {
        return namedSuggesters.find(key).orElse(null);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public ArgumentTypeAdapter<?> resolve(Class<?> type, @Nullable Class<?> genericElementType, @Nullable Arg argMeta) {
        if (type == String.class) {
            if (argMeta != null && argMeta.greedy()) {
                return ArgumentTypeAdapter.nativeType(StringArgumentType.greedyString(), StringArgumentType::getString, null);
            }
            if (argMeta != null && argMeta.quoted()) {
                return ArgumentTypeAdapter.nativeType(StringArgumentType.string(), StringArgumentType::getString, null);
            }
            return ArgumentTypeAdapter.nativeType(StringArgumentType.word(), StringArgumentType::getString, null);
        }
        if (type == int.class || type == Integer.class) {
            int min = (argMeta != null && Double.isFinite(argMeta.min())) ? (int) argMeta.min() : Integer.MIN_VALUE;
            int max = (argMeta != null && Double.isFinite(argMeta.max())) ? (int) argMeta.max() : Integer.MAX_VALUE;
            return ArgumentTypeAdapter.nativeType(IntegerArgumentType.integer(min, max), IntegerArgumentType::getInteger, null);
        }
        if (type == long.class || type == Long.class) {
            long min = (argMeta != null && Double.isFinite(argMeta.min())) ? (long) argMeta.min() : Long.MIN_VALUE;
            long max = (argMeta != null && Double.isFinite(argMeta.max())) ? (long) argMeta.max() : Long.MAX_VALUE;
            return ArgumentTypeAdapter.nativeType(LongArgumentType.longArg(min, max), LongArgumentType::getLong, null);
        }
        if (type == double.class || type == Double.class) {
            double min = (argMeta != null && Double.isFinite(argMeta.min())) ? argMeta.min() : -Double.MAX_VALUE;
            double max = (argMeta != null && Double.isFinite(argMeta.max())) ? argMeta.max() : Double.MAX_VALUE;
            return ArgumentTypeAdapter.nativeType(DoubleArgumentType.doubleArg(min, max), DoubleArgumentType::getDouble, null);
        }
        if (type == float.class || type == Float.class) {
            float min = (argMeta != null && Double.isFinite(argMeta.min())) ? (float) argMeta.min() : -Float.MAX_VALUE;
            float max = (argMeta != null && Double.isFinite(argMeta.max())) ? (float) argMeta.max() : Float.MAX_VALUE;
            return ArgumentTypeAdapter.nativeType(FloatArgumentType.floatArg(min, max), FloatArgumentType::getFloat, null);
        }
        if (type == NamespacedKey.class) {
            return adapters.computeIfAbsent(type, ignored -> createKeyAdapter());
        }
        if (type == Player.class) {
            ArgumentTypeAdapter<?> custom = adapters.get(Player.class);
            if (custom != null) {
                return custom;
            }
            return adapters.computeIfAbsent(Player.class, k -> createPlayerAdapter().withMessages(messages));
        }
        if (type == List.class && genericElementType == Player.class) {
            return createPlayersAdapter();
        }
        ArgumentTypeAdapter<?> direct = adapters.get(type);
        if (direct != null) {
            return direct;
        }
        if (type.isEnum()) {
            return ENUM_ADAPTERS.get(type).withMessages(messages);
        }
        throw new IllegalArgumentException("No ArgumentTypeAdapter registered for type: " + type.getName());
    }

    private ArgumentTypeAdapter<NamespacedKey> createKeyAdapter() {
        try {
            return ArgumentTypeAdapter.nativeType(ArgumentTypes.namespacedKey(),
                    (ctx, name) -> ctx.getArgument(name, NamespacedKey.class), null);
        } catch (IllegalStateException | NoSuchElementException | LinkageError ignored) {
            var keyType = new io.papermc.paper.command.brigadier.argument.CustomArgumentType<String, String>() {
                @Override
                public String parse(com.mojang.brigadier.StringReader reader) {
                    int start = reader.getCursor();
                    while (reader.canRead() && !Character.isWhitespace(reader.peek())) {
                        reader.skip();
                    }
                    return reader.getString().substring(start, reader.getCursor());
                }

                @Override
                public com.mojang.brigadier.arguments.ArgumentType<String> getNativeType() {
                    return StringArgumentType.word();
                }
            };
            return ArgumentTypeAdapter.nativeType(keyType, (ctx, name) -> {
                String raw = StringArgumentType.getString(ctx, name);
                NamespacedKey key = NamespacedKey.fromString(raw);
                if (key == null) {
                    CommandMessages catalog = messages.get();
                    var error = catalog.render(catalog.resolveLocale(ctx.getSource().getSender()),
                            CommandMessages.KEY_INVALID_ARG, com.aether.text.TagArgs.of("arg", name, "value", raw));
                    throw new com.mojang.brigadier.exceptions.SimpleCommandExceptionType(
                            Suggest.toBrigadierMessage(error)).create();
                }
                return key;
            }, null);
        }
    }

    private static ArgumentTypeAdapter<Player> createPlayerAdapter() {
        try {
            return ArgumentTypeAdapter.nativeType(
                    ArgumentTypes.player(),
                    (ctx, name) -> {
                        PlayerSelectorArgumentResolver resolver = ctx.getArgument(name, PlayerSelectorArgumentResolver.class);
                        List<Player> resolved = resolver.resolve(ctx.getSource());
                        return resolved.isEmpty() ? null : resolved.getFirst();
                    },
                    null
            );
        } catch (Throwable ignored) {
            // Headless unit-test fallback when Paper VanillaArgumentProvider is absent
            return ArgumentTypeAdapter.word(
                    Player.class,
                    raw -> Bukkit.getServer() != null ? Optional.ofNullable(Bukkit.getPlayerExact(raw)) : Optional.empty(),
                    ONLINE_PLAYERS,
                    null
            );
        }
    }

    private static ArgumentTypeAdapter<List<Player>> createPlayersAdapter() {
        try {
            return ArgumentTypeAdapter.nativeType(
                    ArgumentTypes.players(),
                    (ctx, name) -> {
                        PlayerSelectorArgumentResolver resolver = ctx.getArgument(name, PlayerSelectorArgumentResolver.class);
                        return resolver.resolve(ctx.getSource());
                    },
                    null
            );
        } catch (Throwable ignored) {
            return ArgumentTypeAdapter.nativeType(
                    StringArgumentType.word(),
                    (ctx, name) -> {
                        String raw = StringArgumentType.getString(ctx, name);
                        Player p = Bukkit.getServer() != null ? Bukkit.getPlayerExact(raw) : null;
                        return p != null ? List.of(p) : List.of();
                    },
                    ONLINE_PLAYERS
            );
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static ArgumentTypeAdapter<?> createEnumAdapter(Class<?> rawEnum) {
        Class<? extends Enum> enumClass = (Class<? extends Enum>) rawEnum;
        Enum<?>[] constants = enumClass.getEnumConstants();
        List<Suggest.Item> items = Arrays.stream(constants)
                .map(e -> Suggest.item(e.name().toLowerCase(Locale.ROOT)))
                .toList();
        return ArgumentTypeAdapter.word(
                (Class) enumClass,
                raw -> {
                    String norm = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_');
                    for (Enum<?> c : constants) {
                        if (c.name().equalsIgnoreCase(norm)) {
                            return Optional.of(c);
                        }
                    }
                    return Optional.empty();
                },
                SuggestionSource.fixed(items),
                null
        );
    }

    public static Optional<OfflinePlayer> resolveOfflinePlayer(String raw) {
        if (raw == null || raw.isBlank() || Bukkit.getServer() == null) {
            return Optional.empty();
        }
        Player online = Bukkit.getPlayerExact(raw);
        if (online != null) {
            return Optional.of(online);
        }
        try {
            UUID uuid = UUID.fromString(raw);
            Player onlineById = Bukkit.getPlayer(uuid);
            if (onlineById != null) {
                return Optional.of(onlineById);
            }
            var hub = com.aether.runtime.hub.AetherServiceHub.shared();
            var cache = hub != null ? hub.findEngine(com.aether.runtime.PlayerIdentityCache.class) : null;
            if (cache != null) {
                var cachedName = cache.findName(uuid);
                if (cachedName.isPresent()) {
                    OfflinePlayer byCachedName = Bukkit.getOfflinePlayerIfCached(cachedName.get());
                    if (byCachedName != null) {
                        return Optional.of(byCachedName);
                    }
                }
            }
            return Optional.empty();
        } catch (IllegalArgumentException ignored) {
        }
        OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(raw);
        return Optional.ofNullable(cached);
    }

    private static Optional<Biome> resolveBiome(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            NamespacedKey key = raw.contains(":")
                    ? NamespacedKey.fromString(raw.toLowerCase(Locale.ROOT))
                    : NamespacedKey.minecraft(raw.toLowerCase(Locale.ROOT));
            if (key != null) {
                var reg = RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME);
                if (reg != null) {
                    return Optional.ofNullable(reg.get(key));
                }
            }
        } catch (Throwable ignored) {
        }
        return Optional.empty();
    }
}
