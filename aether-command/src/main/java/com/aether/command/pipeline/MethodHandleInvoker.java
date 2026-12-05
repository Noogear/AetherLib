package com.aether.command.pipeline;

import com.aether.command.CommandContext;
import com.aether.command.annotation.Arg;
import com.aether.command.annotation.Confirm;
import com.aether.command.annotation.Cooldown;
import com.aether.command.annotation.ExecThread;
import com.aether.command.annotation.Perm;
import com.aether.command.annotation.PlayerOnly;
import com.aether.command.annotation.RichText;
import com.aether.command.annotation.Sub;
import com.aether.command.dsl.CommandSpec;
import com.aether.command.spi.CommandAbortException;
import com.aether.command.spi.CommandMessages;
import com.aether.command.spi.PermissionChecker;
import com.aether.text.AetherTagPack;
import com.aether.text.SafeMiniMessage;
import com.aether.text.SafeProfile;
import com.aether.text.SanitizedText;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Compile-once annotation scanner translating {@link Sub}-annotated Java methods into
 * {@link CommandSpec} IR backed by pre-compiled {@link MethodHandle}s and fixed {@link ParamBinder}
 * arrays (zero runtime reflection during command dispatch).
 */
public final class MethodHandleInvoker {

    @FunctionalInterface
    private interface ParamBinder {
        @Nullable Object bind(CommandContext ctx) throws Throwable;
    }

    private MethodHandleInvoker() {
    }

    public static List<CommandSpec> scan(
            Object instance,
            String ownerId,
            Set<Class<?>> registeredContextTypes,
            PermissionChecker permissions,
            Function<String, String> propertyResolver
    ) {
        Class<?> clazz = instance.getClass();
        Perm classPerm = clazz.getAnnotation(Perm.class);
        boolean classPlayerOnly = clazz.isAnnotationPresent(PlayerOnly.class);

        List<CommandSpec> specs = new ArrayList<>();
        Method[] methods = clazz.getDeclaredMethods();
        Arrays.sort(methods, java.util.Comparator.comparing(Method::getName));

        for (Method method : methods) {
            Sub sub = method.getAnnotation(Sub.class);
            if (sub == null) {
                continue;
            }
            specs.add(compileMethod(
                    instance,
                    method,
                    sub,
                    classPerm,
                    classPlayerOnly,
                    ownerId,
                    registeredContextTypes,
                    permissions,
                    propertyResolver
            ));
        }
        return specs;
    }

    private static CommandSpec compileMethod(
            Object instance,
            Method method,
            Sub sub,
            @Nullable Perm classPerm,
            boolean classPlayerOnly,
            String ownerId,
            Set<Class<?>> registeredContextTypes,
            PermissionChecker permissions,
            Function<String, String> propertyResolver
    ) {
        String routeRaw = propertyResolver.apply(sub.value());
        List<CommandSpec.Segment> routeSegments = new ArrayList<>(CommandSpec.parseRoute(routeRaw));

        // Merge explicit @Sub(aliases = {...}) onto the first LiteralSegment
        if (sub.aliases().length > 0 && !routeSegments.isEmpty() && routeSegments.getFirst() instanceof CommandSpec.LiteralSegment firstLit) {
            List<String> mergedAliases = new ArrayList<>(firstLit.aliases());
            for (String alias : sub.aliases()) {
                String resolved = propertyResolver.apply(alias).trim();
                if (!resolved.isEmpty() && !resolved.equals(firstLit.literal()) && !mergedAliases.contains(resolved)) {
                    mergedAliases.add(resolved);
                }
            }
            routeSegments.set(0, new CommandSpec.LiteralSegment(firstLit.literal(), mergedAliases));
        }

        // Map any arg segments already declared inside @Sub("give <targets> <job> [level]")
        Map<String, Integer> routeArgIndices = new HashMap<>();
        for (int i = 0; i < routeSegments.size(); i++) {
            if (routeSegments.get(i) instanceof CommandSpec.ArgSegment a) {
                routeArgIndices.put(a.name(), i);
            }
        }

        Parameter[] params = method.getParameters();
        ParamBinder[] binders = new ParamBinder[params.length];
        int[] slots = new int[routeSegments.size() + params.length];
        int nextSlot = 0;
        for (int i = 0; i < routeSegments.size(); i++) {
            if (routeSegments.get(i) instanceof CommandSpec.ArgSegment) {
                slots[i] = nextSlot++;
            }
        }
        boolean inferredPlayerOnly = classPlayerOnly || method.isAnnotationPresent(PlayerOnly.class);

        for (int i = 0; i < params.length; i++) {
            Parameter p = params[i];
            Class<?> rawType = p.getType();
            Arg argAnn = p.getAnnotation(Arg.class);
            RichText richAnn = p.getAnnotation(RichText.class);

            // Built-in or registered implicit context parameters (do not consume user command tokens)
            if (argAnn == null && richAnn == null && isImplicitContextParam(i, rawType, p.getName(), routeArgIndices, registeredContextTypes)) {
                if (rawType == Player.class) {
                    inferredPlayerOnly = true;
                    binders[i] = CommandContext::requirePlayer;
                } else {
                    binders[i] = ctx -> ctx.requireContext(rawType);
                }
                continue;
            }

            // Explicit command argument parameter
            boolean isOptionalWrapper = rawType == Optional.class;
            Class<?> unwrappedType = isOptionalWrapper ? extractFirstGenericClass(p.getParameterizedType()) : rawType;
            Class<?> elemType = unwrappedType == List.class ? extractFirstGenericClass(p.getParameterizedType()) : null;

            String argName = resolveArgName(p, argAnn);
            boolean hasDefault = argAnn != null && !Arg.UNSET.equals(argAnn.def());
            boolean optional = isOptionalWrapper || hasDefault || (argAnn != null && argAnn.optional());
            String defaultRaw = hasDefault ? propertyResolver.apply(argAnn.def()) : null;
            String suggesterKey = (argAnn != null && !argAnn.suggest().isBlank()) ? argAnn.suggest().trim() : null;

            // If @RichText is present, collect raw String from Brigadier and sanitize at bind time
            Class<?> brigadierTargetType = (richAnn != null) ? String.class : unwrappedType;
            boolean greedy = (argAnn != null && argAnn.greedy()) || (richAnn != null && richAnn.greedy());

            Integer existingIdx = routeArgIndices.get(argName);
            if (existingIdx != null) {
                CommandSpec.ArgSegment prev = (CommandSpec.ArgSegment) routeSegments.get(existingIdx);
                boolean mergedOptional = optional || prev.optional();
                String mergedDefault = defaultRaw != null ? defaultRaw : prev.defaultValue();
                boolean mergedGreedy = greedy || prev.inlineGreedy();
                routeSegments.set(existingIdx, new CommandSpec.ArgSegment(
                        argName, brigadierTargetType, elemType, mergedOptional, mergedDefault,
                        argAnn, richAnn, prev.inlineMin(), prev.inlineMax(), mergedGreedy,
                        prev.suggesterOverride(), suggesterKey != null ? suggesterKey : prev.suggesterKey()
                ));
                optional = mergedOptional;
                defaultRaw = mergedDefault;
            } else {
                existingIdx = routeSegments.size();
                slots[existingIdx] = nextSlot++;
                routeSegments.add(new CommandSpec.ArgSegment(
                        argName, brigadierTargetType, elemType, optional, defaultRaw,
                        argAnn, richAnn, null, null, greedy, null, suggesterKey
                ));
            }

            binders[i] = createArgBinder(slots[existingIdx], rawType, unwrappedType, isOptionalWrapper, defaultRaw, richAnn, permissions);
        }

        MethodHandle handle = unreflectBound(instance, method);
        int arity = params.length;
        MethodHandle generic = handle.asType(MethodType.genericMethodType(arity));
        MethodHandle invoker = arity <= 6 ? generic : generic.asSpreader(Object[].class, arity);

        CommandSpec spec = new CommandSpec(routeSegments)
                .owner(ownerId)
                .playerOnly(inferredPlayerOnly)
                .hidden(sub.hidden())
                .category(sub.category())
                .desc(propertyResolver.apply(sub.desc()))
                .usage(propertyResolver.apply(sub.usage()));

        Perm methodPerm = method.getAnnotation(Perm.class);
        Perm permission = methodPerm != null ? methodPerm : classPerm;
        if (permission != null) {
            spec.perm(Arrays.stream(permission.value()).map(propertyResolver).toArray(String[]::new))
                    .permissionMetadata(permission.def(),
                            Arrays.stream(permission.bundles()).map(propertyResolver).toList(),
                            permission.hideWithoutPerm(), propertyResolver.apply(permission.description()));
        }

        Cooldown cd = method.getAnnotation(Cooldown.class);
        if (cd != null) {
            spec.cooldown(propertyResolver.apply(cd.value()), propertyResolver.apply(cd.bypass()), cd.perPlayer());
        }

        Confirm confirm = method.getAnnotation(Confirm.class);
        if (confirm != null) {
            spec.confirm(confirm.timeoutSeconds(), propertyResolver.apply(confirm.messageKey()), confirm.preferDialog());
        }

        ExecThread execThread = method.getAnnotation(ExecThread.class);
        if (execThread != null) {
            spec.thread(execThread.value());
        }

        spec.exec(ctx -> switch (arity) {
            case 0 -> (Object) invoker.invokeExact();
            case 1 -> (Object) invoker.invokeExact(binders[0].bind(ctx));
            case 2 -> (Object) invoker.invokeExact(binders[0].bind(ctx), binders[1].bind(ctx));
            case 3 -> (Object) invoker.invokeExact(binders[0].bind(ctx), binders[1].bind(ctx), binders[2].bind(ctx));
            case 4 -> (Object) invoker.invokeExact(binders[0].bind(ctx), binders[1].bind(ctx), binders[2].bind(ctx), binders[3].bind(ctx));
            case 5 -> (Object) invoker.invokeExact(binders[0].bind(ctx), binders[1].bind(ctx), binders[2].bind(ctx), binders[3].bind(ctx), binders[4].bind(ctx));
            case 6 -> (Object) invoker.invokeExact(binders[0].bind(ctx), binders[1].bind(ctx), binders[2].bind(ctx), binders[3].bind(ctx), binders[4].bind(ctx), binders[5].bind(ctx));
            default -> {
                Object[] invokeArgs = new Object[arity];
                for (int i = 0; i < arity; i++) {
                    invokeArgs[i] = binders[i].bind(ctx);
                }
                yield (Object) invoker.invokeExact(invokeArgs);
            }
        });
        return spec;
    }

    private static boolean isImplicitContextParam(
            int index,
            Class<?> rawType,
            String paramName,
            Map<String, Integer> routeArgIndices,
            Set<Class<?>> registeredContextTypes
    ) {
        if (rawType == CommandContext.class || rawType == CommandSourceStack.class
                || rawType == CommandSender.class || rawType == Locale.class) {
            return true;
        }
        if (rawType == Player.class) {
            // Treat Player as the executing sender only when it is the first parameter (or follows CommandContext)
            // and is not explicitly referenced as a <name> argument in the route template.
            return index == 0 && !routeArgIndices.containsKey(paramName);
        }
        return registeredContextTypes.contains(rawType);
    }

    private static ParamBinder createArgBinder(
            int slot,
            Class<?> declaredType,
            Class<?> unwrappedType,
            boolean isOptionalWrapper,
            @Nullable String defaultRaw,
            @Nullable RichText richText,
            PermissionChecker permissions
    ) {
        if (richText != null) {
            SafeProfile profile = richText.profile();
            String colorPerm = richText.colorPermission();
            int minVis = richText.minVisible();
            int maxVis = richText.maxVisible();
            int maxRaw = richText.maxRaw();
            boolean wantsComponent = unwrappedType == Component.class;

            return ctx -> {
                String raw = ctx.argAt(slot);
                if (raw == null) {
                    raw = defaultRaw;
                }
                if (raw == null) {
                    return isOptionalWrapper ? Optional.empty() : null;
                }
                SafeProfile effective = profile;
                if (colorPerm != null && !colorPerm.isBlank() && !permissions.hasPermission(ctx.sender(), colorPerm)) {
                    effective = SafeProfile.PLAIN;
                }
                SafeMiniMessage.ParseOutcome outcome = SafeMiniMessage.parseAndValidate(effective, raw, minVis, maxVis, maxRaw);
                if (!outcome.isOk() || outcome.text() == null) {
                    String errKey = switch (outcome.error()) {
                        case RAW_TOO_LONG -> CommandMessages.KEY_RICHTEXT_RAW_TOO_LONG;
                        case VISIBLE_TOO_SHORT -> CommandMessages.KEY_RICHTEXT_TOO_SHORT;
                        case VISIBLE_TOO_LONG -> CommandMessages.KEY_RICHTEXT_TOO_LONG;
                        case null -> CommandMessages.KEY_INVALID_ARG;
                    };
                    throw CommandAbortException.key(errKey, "limit", outcome.limit(), "length", outcome.measuredLength());
                }
                SanitizedText st = outcome.text();
                Object val = wantsComponent ? st.component() : st;
                return isOptionalWrapper ? Optional.of(val) : val;
            };
        }

        Object preParsedDefault = defaultRaw != null ? parseDefaultValue(unwrappedType, defaultRaw) : primitiveZero(declaredType);
        return ctx -> {
            Object present = ctx.argAt(slot);
            if (present != null) {
                return isOptionalWrapper ? Optional.of(present) : present;
            }
            if (isOptionalWrapper) {
                return Optional.ofNullable(preParsedDefault);
            }
            return preParsedDefault;
        };
    }

    private static @Nullable Object parseDefaultValue(Class<?> type, String raw) {
        if (type == String.class) return raw;
        if (type == int.class || type == Integer.class) return Integer.parseInt(raw.trim());
        if (type == long.class || type == Long.class) return Long.parseLong(raw.trim());
        if (type == double.class || type == Double.class) return Double.parseDouble(raw.trim());
        if (type == float.class || type == Float.class) return Float.parseFloat(raw.trim());
        if (type == boolean.class || type == Boolean.class) return Boolean.parseBoolean(raw.trim());
        if (type == Duration.class) {
            long secs = AetherTagPack.parseDurationSeconds(raw);
            return Duration.ofSeconds(Math.max(0L, secs));
        }
        if (type.isEnum()) {
            for (Object c : type.getEnumConstants()) {
                if (((Enum<?>) c).name().equalsIgnoreCase(raw.trim().replace('-', '_'))) {
                    return c;
                }
            }
        }
        return raw;
    }

    private static @Nullable Object primitiveZero(Class<?> type) {
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0;
        if (type == float.class) return 0.0f;
        if (type == boolean.class) return false;
        return null;
    }

    private static String resolveArgName(Parameter p, @Nullable Arg ann) {
        if (ann != null && !ann.value().isBlank()) {
            return ann.value().trim();
        }
        return p.getName();
    }

    private static Class<?> extractFirstGenericClass(Type genericType) {
        if (genericType instanceof ParameterizedType pt) {
            Type[] args = pt.getActualTypeArguments();
            if (args.length > 0 && args[0] instanceof Class<?> c) {
                return c;
            }
        }
        return String.class;
    }

    private static MethodHandle unreflectBound(Object instance, Method method) {
        try {
            method.setAccessible(true);
            return MethodHandles.lookup().unreflect(method).bindTo(instance);
        } catch (IllegalAccessException ex) {
            throw new IllegalStateException("Failed to compile MethodHandle for " + method, ex);
        }
    }
}
