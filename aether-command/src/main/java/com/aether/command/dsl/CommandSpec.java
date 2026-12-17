package com.aether.command.dsl;

import com.aether.command.CommandContext;
import com.aether.command.annotation.Arg;
import com.aether.command.annotation.ExecThread;
import com.aether.command.annotation.RichText;
import com.aether.command.argument.SuggestionSource;
import com.aether.command.help.CommandMeta;
import com.aether.registry.RegistrationHandle;
import com.aether.registry.SchemaDescriptor;
import com.aether.registry.TypeRegistry;
import com.aether.text.AetherTagPack;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionDefault;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Unified command intermediate representation (IR) shared by both the annotation frontend and the
 * concise Route DSL frontend.
 */
public final class CommandSpec {

    public record RouteArgType(
            String primaryKey,
            List<String> aliases,
            Class<?> type,
            @Nullable Class<?> genericElementType,
            boolean greedy,
            @Nullable SchemaDescriptor schema
    ) implements SchemaDescriptor.Described {
        public RouteArgType {
            primaryKey = TypeRegistry.normalizeKey(primaryKey);
            aliases = aliases == null ? List.of() : List.copyOf(aliases);
            type = Objects.requireNonNull(type, "type");
        }

        public static RouteArgType of(String primaryKey, Class<?> type, SchemaDescriptor.ParamKind kind, String... aliases) {
            return of(primaryKey, type, null, false, kind, aliases);
        }

        public static RouteArgType of(String primaryKey, Class<?> type, @Nullable Class<?> elemType,
                                      boolean greedy, SchemaDescriptor.ParamKind kind, String... aliases) {
            List<String> aliasList = aliases == null ? List.of() : List.of(aliases);
            SchemaDescriptor desc = SchemaDescriptor.builder(primaryKey)
                    .aliases(aliasList)
                    .category("command_arg")
                    .owner("aether-command")
                    .meta("javaType", type.getName())
                    .meta("paramKind", kind.name())
                    .meta("greedy", greedy)
                    .build();
            return new RouteArgType(primaryKey, aliasList, type, elemType, greedy, desc);
        }

        @Override
        public SchemaDescriptor schema() {
            return schema != null ? schema : SchemaDescriptor.minimal(primaryKey, aliases);
        }
    }

    private static final TypeRegistry<RouteArgType> DEFAULT_ROUTE_TYPES = createDefaultRouteTypes();

    private static TypeRegistry<RouteArgType> createDefaultRouteTypes() {
        var reg = new TypeRegistry<RouteArgType>();
        List<RouteArgType> builtins = List.of(
                RouteArgType.of("int", Integer.class, SchemaDescriptor.ParamKind.INTEGER, "integer"),
                RouteArgType.of("long", Long.class, SchemaDescriptor.ParamKind.INTEGER),
                RouteArgType.of("double", Double.class, SchemaDescriptor.ParamKind.NUMBER),
                RouteArgType.of("float", Float.class, SchemaDescriptor.ParamKind.NUMBER),
                RouteArgType.of("bool", Boolean.class, SchemaDescriptor.ParamKind.BOOLEAN, "boolean"),
                RouteArgType.of("player", Player.class, SchemaDescriptor.ParamKind.TARGET),
                RouteArgType.of("players", List.class, Player.class, false, SchemaDescriptor.ParamKind.LIST),
                RouteArgType.of("offline", OfflinePlayer.class, SchemaDescriptor.ParamKind.TARGET, "offlineplayer"),
                RouteArgType.of("duration", Duration.class, SchemaDescriptor.ParamKind.DURATION, "time"),
                RouteArgType.of("world", World.class, SchemaDescriptor.ParamKind.STRING),
                RouteArgType.of("key", NamespacedKey.class, SchemaDescriptor.ParamKind.REF, "namespacedkey"),
                RouteArgType.of("biome", Biome.class, SchemaDescriptor.ParamKind.STRING),
                RouteArgType.of("material", Material.class, SchemaDescriptor.ParamKind.MATERIAL, "mat"),
                RouteArgType.of("greedy", String.class, null, true, SchemaDescriptor.ParamKind.STRING, "text")
        );
        for (RouteArgType entry : builtins) {
            reg.register(entry.primaryKey(), entry, "aether-command", TypeRegistry.DEFAULT_PRIORITY, entry.aliases());
        }
        return reg;
    }

    public static TypeRegistry<RouteArgType> routeTypes() {
        return DEFAULT_ROUTE_TYPES;
    }

    public static RegistrationHandle registerRouteType(RouteArgType routeType, String owner, int priority) {
        Objects.requireNonNull(routeType, "routeType");
        return DEFAULT_ROUTE_TYPES.register(routeType.primaryKey(), routeType, owner, priority, routeType.aliases());
    }

    public sealed interface Segment permits LiteralSegment, ArgSegment {
    }

    public record LiteralSegment(String literal, List<String> aliases) implements Segment {
        public LiteralSegment {
            Objects.requireNonNull(literal, "literal");
            aliases = aliases != null ? List.copyOf(aliases) : List.of();
        }

        public List<String> allNames() {
            if (aliases.isEmpty()) {
                return List.of(literal);
            }
            List<String> all = new ArrayList<>(1 + aliases.size());
            all.add(literal);
            all.addAll(aliases);
            return all;
        }
    }

    public record ArgSegment(
            String name,
            Class<?> type,
            @Nullable Class<?> genericElementType,
            boolean optional,
            @Nullable String defaultValue,
            @Nullable Arg argMeta,
            @Nullable RichText richText,
            @Nullable Double inlineMin,
            @Nullable Double inlineMax,
            boolean inlineGreedy,
            @Nullable SuggestionSource suggesterOverride,
            @Nullable String suggesterKey
    ) implements Segment {
        public ArgSegment {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(type, "type");
        }
    }

    @FunctionalInterface
    public interface Handler {
        @Nullable Object handle(CommandContext ctx) throws Throwable;
    }

    private List<Segment> segments;
    private final String branchKey;
    private final String derivedUsage;
    private List<String> permissions = List.of();
    private PermissionDefault permissionDefault = PermissionDefault.OP;
    private List<String> permissionBundles = List.of();
    private boolean hideWithoutPerm = true;
    private String permissionDescription = "";
    private boolean hidden;
    private boolean playerOnly;
    private String category = "general";
    private String descriptionKey = "";
    private @Nullable String usageOverride;
    private String ownerId = "core";
    private long cooldownMillis;
    private @Nullable String cooldownBypass;
    private boolean cooldownPerPlayer = true;
    private int confirmTimeoutSeconds;
    private String confirmMessageKey = "";
    private ExecThread.Policy threadPolicy = ExecThread.Policy.CALLER;
    private @Nullable Handler handler;

    public CommandSpec(List<Segment> segments) {
        this.segments = List.copyOf(segments);
        var keys = new java.util.StringJoiner("/");
        var names = new java.util.HashSet<String>();
        boolean optionalTail = false;
        boolean greedyTail = false;
        for (Segment segment : this.segments) {
            if (greedyTail || (optionalTail && !(segment instanceof ArgSegment arg && arg.optional()))) {
                throw new IllegalArgumentException("Required segment after optional or greedy argument: " + segments);
            }
            if (segment instanceof LiteralSegment literal) {
                keys.add(literal.literal().toLowerCase(Locale.ROOT));
            } else if (segment instanceof ArgSegment arg) {
                if (!names.add(arg.name())) {
                    throw new IllegalArgumentException("Duplicate argument " + arg.name());
                }
                keys.add("{" + arg.name() + "}");
                optionalTail = arg.optional();
                greedyTail = arg.inlineGreedy();
            }
        }
        branchKey = keys.toString();
        derivedUsage = buildUsage();
    }

    /**
     * Parses a compact route template such as:
     * <ul>
     *   <li>{@code "reload"}</li>
     *   <li>{@code "menu|panel"}</li>
     *   <li>{@code "give <targets:players> <job> [level:int=1..100] [amount:int=1..64]"}</li>
     *   <li>{@code "rename <name...>"}</li>
     * </ul>
     */
    public static CommandSpec route(@Nullable String template) {
        return new CommandSpec(parseRoute(template));
    }

    public static List<Segment> parseRoute(@Nullable String template) {
        return parseRoute(template, DEFAULT_ROUTE_TYPES);
    }

    public static List<Segment> parseRoute(@Nullable String template, TypeRegistry<RouteArgType> routeTypes) {
        Objects.requireNonNull(routeTypes, "routeTypes");
        if (template == null || template.isBlank()) {
            return List.of();
        }
        String[] rawTokens = template.trim().split("\\s+");
        List<Segment> out = new ArrayList<>(rawTokens.length);
        for (String tok : rawTokens) {
            if (tok.isEmpty()) {
                continue;
            }
            if ((tok.startsWith("<") && tok.endsWith(">")) || (tok.startsWith("[") && tok.endsWith("]"))) {
                boolean optional = tok.startsWith("[");
                String inner = tok.substring(1, tok.length() - 1).trim();
                boolean greedy = inner.endsWith("...");
                if (greedy) {
                    inner = inner.substring(0, inner.length() - 3).trim();
                }
                String name = inner;
                Class<?> type = String.class;
                Class<?> elemType = null;
                String defVal = null;
                Double min = null;
                Double max = null;

                int colon = inner.indexOf(':');
                if (colon > 0) {
                    name = inner.substring(0, colon).trim();
                    String spec = inner.substring(colon + 1).trim();
                    int eq = spec.indexOf('=');
                    String typeToken = eq >= 0 ? spec.substring(0, eq).trim() : spec;
                    String valueToken = eq >= 0 ? spec.substring(eq + 1).trim() : null;

                    if (valueToken != null && !valueToken.isEmpty()) {
                        int dots = valueToken.indexOf("..");
                        if (dots >= 0) {
                            String lo = valueToken.substring(0, dots).trim();
                            String hi = valueToken.substring(dots + 2).trim();
                            if (!lo.isEmpty()) min = Double.parseDouble(lo);
                            if (!hi.isEmpty()) max = Double.parseDouble(hi);
                        } else {
                            defVal = valueToken;
                        }
                    }
                    RouteArgType resolved = routeTypes.find(typeToken).orElse(null);
                    if (resolved != null) {
                        type = resolved.type();
                        elemType = resolved.genericElementType();
                        greedy = resolved.greedy();
                    } else {
                        type = String.class;
                    }
                } else {
                    int eq = inner.indexOf('=');
                    if (eq > 0) {
                        name = inner.substring(0, eq).trim();
                        defVal = inner.substring(eq + 1).trim();
                    }
                }
                out.add(new ArgSegment(name, type, elemType, optional, defVal, null, null, min, max, greedy, null, null));
            } else {
                String[] parts = tok.split("\\|");
                String primary = parts[0].trim();
                List<String> aliases = parts.length > 1
                        ? Arrays.stream(parts, 1, parts.length).map(String::trim).filter(s -> !s.isEmpty()).toList()
                        : List.of();
                out.add(new LiteralSegment(primary, aliases));
            }
        }
        return out;
    }

    public List<Segment> segments() {
        return segments;
    }

    public CommandSpec perm(String... permissions) {
        this.permissions = Arrays.stream(permissions).filter(Objects::nonNull)
                .map(String::trim).filter(s -> !s.isEmpty()).distinct().toList();
        return this;
    }

    public CommandSpec permissionMetadata(PermissionDefault def, List<String> bundles, boolean hideWithoutPerm,
                                          String description) {
        this.permissionDefault = Objects.requireNonNull(def);
        this.permissionBundles = List.copyOf(bundles);
        this.hideWithoutPerm = hideWithoutPerm;
        this.permissionDescription = Objects.requireNonNull(description);
        return this;
    }

    public CommandSpec hidden(boolean hidden) {
        this.hidden = hidden;
        return this;
    }

    public boolean hidden() { return hidden; }
    public String branchKey() { return branchKey; }

    public CommandSpec playerOnly() {
        this.playerOnly = true;
        return this;
    }

    public CommandSpec playerOnly(boolean playerOnly) {
        this.playerOnly = playerOnly;
        return this;
    }

    public CommandSpec category(@Nullable String category) {
        if (category != null && !category.isBlank()) {
            this.category = category.trim().toLowerCase(Locale.ROOT);
        }
        return this;
    }

    public CommandSpec desc(@Nullable String descriptionKey) {
        this.descriptionKey = descriptionKey != null ? descriptionKey.trim() : "";
        return this;
    }

    public CommandSpec usage(@Nullable String usage) {
        this.usageOverride = (usage == null || usage.isBlank()) ? null : usage.trim();
        return this;
    }

    public CommandSpec owner(@Nullable String ownerId) {
        if (ownerId != null && !ownerId.isBlank()) {
            this.ownerId = ownerId.trim();
        }
        return this;
    }

    public CommandSpec cooldown(Duration duration, @Nullable String bypassPermission) {
        this.cooldownMillis = duration != null ? Math.max(0L, duration.toMillis()) : 0L;
        this.cooldownBypass = (bypassPermission == null || bypassPermission.isBlank()) ? null : bypassPermission.trim();
        return this;
    }

    public CommandSpec cooldown(String durationExpr, @Nullable String bypassPermission, boolean perPlayer) {
        long secs = AetherTagPack.parseDurationSeconds(durationExpr);
        this.cooldownMillis = secs > 0L ? secs * 1000L : 0L;
        this.cooldownBypass = (bypassPermission == null || bypassPermission.isBlank()) ? null : bypassPermission.trim();
        this.cooldownPerPlayer = perPlayer;
        return this;
    }

    public CommandSpec confirm(int timeoutSeconds, @Nullable String messageKey) {
        this.confirmTimeoutSeconds = Math.max(0, timeoutSeconds);
        this.confirmMessageKey = messageKey != null ? messageKey.trim() : "";
        return this;
    }

    public CommandSpec thread(ExecThread.Policy policy) {
        this.threadPolicy = policy != null ? policy : ExecThread.Policy.CALLER;
        return this;
    }

    public CommandSpec suggest(String argName, SuggestionSource source) {
        for (int i = 0; i < segments.size(); i++) {
            if (segments.get(i) instanceof ArgSegment a && a.name().equals(argName)) {
                List<Segment> updated = new ArrayList<>(segments);
                updated.set(i, new ArgSegment(
                        a.name(), a.type(), a.genericElementType(), a.optional(), a.defaultValue(),
                        a.argMeta(), a.richText(), a.inlineMin(), a.inlineMax(), a.inlineGreedy(),
                        source, a.suggesterKey()
                ));
                segments = List.copyOf(updated);
                break;
            }
        }
        return this;
    }

    public CommandSpec exec(Handler handler) {
        this.handler = Objects.requireNonNull(handler, "handler");
        return this;
    }

    public CommandSpec execVoid(Consumer<CommandContext> consumer) {
        Objects.requireNonNull(consumer, "consumer");
        this.handler = ctx -> {
            consumer.accept(ctx);
            return 1;
        };
        return this;
    }

    public CommandSpec playerExec(Function<CommandContext, Object> fn) {
        this.playerOnly = true;
        Objects.requireNonNull(fn, "fn");
        this.handler = fn::apply;
        return this;
    }

    public CommandSpec playerExecVoid(Consumer<CommandContext> consumer) {
        this.playerOnly = true;
        return execVoid(consumer);
    }

    public List<String> permissions() { return permissions; }
    public PermissionDefault permissionDefault() { return permissionDefault; }
    public List<String> permissionBundles() { return permissionBundles; }
    public boolean hideWithoutPerm() { return hideWithoutPerm; }
    public String permissionDescription() { return permissionDescription; }
    public boolean isPlayerOnly() { return playerOnly; }
    public String category() { return category; }
    public String descriptionKey() { return descriptionKey; }
    public String ownerId() { return ownerId; }
    public long cooldownMillis() { return cooldownMillis; }
    public @Nullable String cooldownBypass() { return cooldownBypass; }
    public boolean cooldownPerPlayer() { return cooldownPerPlayer; }
    public int confirmTimeoutSeconds() { return confirmTimeoutSeconds; }
    public String confirmMessageKey() { return confirmMessageKey; }
    public ExecThread.Policy threadPolicy() { return threadPolicy; }
    public @Nullable Handler handler() { return handler; }

    public String primaryLiteral() {
        for (Segment seg : segments) {
            if (seg instanceof LiteralSegment lit) {
                return lit.literal();
            }
        }
        return "";
    }

    public List<String> primaryAliases() {
        for (Segment seg : segments) {
            if (seg instanceof LiteralSegment lit) {
                return lit.aliases();
            }
        }
        return List.of();
    }

    public String deriveUsage() {
        return usageOverride != null ? usageOverride : derivedUsage;
    }

    private String buildUsage() {
        if (segments.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segments.size(); i++) {
            if (i > 0) sb.append(' ');
            Segment seg = segments.get(i);
            if (seg instanceof LiteralSegment lit) {
                sb.append(lit.literal());
            } else if (seg instanceof ArgSegment arg) {
                sb.append(arg.optional() ? '[' : '<')
                        .append(arg.name())
                        .append(arg.optional() ? ']' : '>');
            }
        }
        return sb.toString();
    }

    public CommandMeta toMeta(String slotId) {
        return new CommandMeta(
                slotId,
                segments.stream().takeWhile(LiteralSegment.class::isInstance)
                        .map(LiteralSegment.class::cast).map(LiteralSegment::literal)
                        .collect(java.util.stream.Collectors.joining(" ")),
                primaryAliases(),
                deriveUsage(),
                descriptionKey,
                permissions,
                category,
                ownerId
        );
    }
}
