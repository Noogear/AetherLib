package com.aether.command.argument;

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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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

    private final Map<Class<?>, ArgumentTypeAdapter<?>> adapters = new ConcurrentHashMap<>();
    private final Map<String, SuggestionSource> namedSuggesters = new ConcurrentHashMap<>();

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
                SuggestionSource.strings(ctx -> Bukkit.getServer() != null
                        ? Bukkit.getOnlinePlayers().stream().map(Player::getName).toList()
                        : List.of()),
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

        register(World.class, ArgumentTypeAdapter.word(
                World.class,
                raw -> Bukkit.getServer() != null ? Optional.ofNullable(Bukkit.getWorld(raw)) : Optional.empty(),
                SuggestionSource.strings(ctx -> Bukkit.getServer() != null
                        ? Bukkit.getWorlds().stream().map(World::getName).toList()
                        : List.of()),
                null
        ));

        register(Material.class, ArgumentTypeAdapter.word(
                Material.class,
                raw -> Optional.ofNullable(Material.matchMaterial(raw)),
                SuggestionSource.strings(ctx -> Arrays.stream(Material.values())
                        .filter(m -> !m.isLegacy())
                        .map(m -> m.name().toLowerCase(Locale.ROOT))
                        .toList()),
                null
        ));

        register(Biome.class, ArgumentTypeAdapter.word(
                Biome.class,
                ArgumentRegistry::resolveBiome,
                SuggestionSource.strings(ctx -> listBiomeKeys()),
                null
        ));

        namedSuggesters.put("online_players", SuggestionSource.strings(ctx ->
                Bukkit.getServer() != null ? Bukkit.getOnlinePlayers().stream().map(Player::getName).toList() : List.of()));
    }

    public <T> AutoCloseable register(Class<T> type, ArgumentTypeAdapter<T> adapter) {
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

    public AutoCloseable registerSuggester(String key, SuggestionSource source) {
        String norm = key.trim().toLowerCase(Locale.ROOT);
        Objects.requireNonNull(source, "source");
        namedSuggesters.put(norm, source);
        return () -> namedSuggesters.remove(norm, source);
    }

    public @Nullable SuggestionSource suggester(@Nullable String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        return namedSuggesters.get(key.trim().toLowerCase(Locale.ROOT));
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
            return adapters.computeIfAbsent(type, k -> createEnumAdapter(k).withMessages(messages));
        }
        throw new IllegalArgumentException("No ArgumentTypeAdapter registered for type: " + type.getName());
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
                    SuggestionSource.strings(ctx -> Bukkit.getServer() != null
                            ? Bukkit.getOnlinePlayers().stream().map(Player::getName).toList() : List.of()),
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
                    SuggestionSource.strings(ctx -> Bukkit.getServer() != null
                            ? Bukkit.getOnlinePlayers().stream().map(Player::getName).toList() : List.of())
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
                (ctx, rem) -> java.util.concurrent.CompletableFuture.completedFuture(items),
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
            return Optional.of(Bukkit.getOfflinePlayer(uuid));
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

    private static List<String> listBiomeKeys() {
        List<String> keys = new ArrayList<>();
        try {
            var reg = RegistryAccess.registryAccess().getRegistry(RegistryKey.BIOME);
            if (reg != null) {
                for (Biome b : reg) {
                    keys.add(b.key().value());
                }
            }
        } catch (Throwable ignored) {
        }
        return keys;
    }
}
