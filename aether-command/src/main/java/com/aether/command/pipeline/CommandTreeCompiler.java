package com.aether.command.pipeline;

import com.aether.command.argument.ArgumentRegistry;
import com.aether.command.argument.ArgumentTypeAdapter;
import com.aether.command.dsl.CommandSpec;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/**
 * Merges flat {@link CommandSpec} routes sharing common literal/argument prefixes into a clean,
 * conflict-free Paper Brigadier {@link LiteralArgumentBuilder} tree backed by
 * {@link DynamicBranchProxy} nodes and automatic bottom-up permission aggregation.
 */
public final class CommandTreeCompiler {

    public record CompiledBranchEntry(
            CommandSpec spec,
            DynamicBranchProxy proxy
    ) {
    }

    private static final class TrieNode {
        final Map<String, TrieNode> literalChildren = new LinkedHashMap<>();
        final Map<String, ArgChild> argChildren = new LinkedHashMap<>();
        final List<DynamicBranchProxy> subtreeProxies = new ArrayList<>();
        @Nullable DynamicBranchProxy terminalProxy;
    }

    private record ArgChild(CommandSpec.ArgSegment segment, TrieNode node) {
    }

    private static final class AvailableLiteralBuilder extends LiteralArgumentBuilder<CommandSourceStack> {
        AvailableLiteralBuilder(String literal) {
            super(literal);
        }

        @Override
        public LiteralCommandNode<CommandSourceStack> build() {
            var node = new LiteralCommandNode<CommandSourceStack>(
                    getLiteral(), getCommand(), getRequirement(), getRedirect(), getRedirectModifier(), isFork()) {
                @Override
                public CompletableFuture<Suggestions> listSuggestions(
                        CommandContext<CommandSourceStack> ctx, SuggestionsBuilder builder
                ) {
                    // Brigadier calls listSuggestions on every child, including unusable literals.
                    return canUse(ctx.getSource()) ? super.listSuggestions(ctx, builder) : builder.buildFuture();
                }
            };
            for (var child : getArguments()) {
                node.addChild(child);
            }
            return node;
        }
    }

    private CommandTreeCompiler() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> compileRoot(
            String rootLiteral,
            @Nullable Predicate<CommandSourceStack> explicitRootRequires,
            @Nullable DynamicBranchProxy rootExecutorProxy,
            List<CompiledBranchEntry> branches,
            ArgumentRegistry argRegistry
    ) {
        TrieNode rootTrie = new TrieNode();
        if (rootExecutorProxy != null) {
            rootTrie.terminalProxy = rootExecutorProxy;
            rootTrie.subtreeProxies.add(rootExecutorProxy);
        }

        for (CompiledBranchEntry entry : branches) {
            insertRoute(rootTrie, entry.spec(), entry.proxy());
        }

        LiteralArgumentBuilder<CommandSourceStack> root = new AvailableLiteralBuilder(rootLiteral);
        if (explicitRootRequires != null) {
            root.requires(explicitRootRequires);
        } else if (!rootTrie.subtreeProxies.isEmpty()) {
            root.requires(requirements(rootTrie.subtreeProxies));
        }

        if (rootTrie.terminalProxy != null) {
            DynamicBranchProxy p = rootTrie.terminalProxy;
            root.executes(ctx -> p.execute(ctx, 0));
        }

        if (rootTrie.terminalProxy == null && !rootTrie.argChildren.isEmpty()) {
            for (ArgChild arg : rootTrie.argChildren.values()) {
                if (arg.segment().optional() && arg.node().terminalProxy != null) {
                    DynamicBranchProxy terminal = arg.node().terminalProxy;
                    root.executes(ctx -> terminal.execute(ctx, 0));
                    break;
                }
            }
        }
        attachChildren(root, rootTrie, argRegistry, 0);
        return root;
    }

    private static void insertRoute(TrieNode root, CommandSpec spec, DynamicBranchProxy proxy) {
        List<CommandSpec.Segment> segs = spec.segments();
        root.subtreeProxies.add(proxy);
        if (segs.isEmpty()) {
            root.terminalProxy = proxy;
            return;
        }
        insertAt(root, segs, 0, proxy);
    }

    private static void insertAt(
            TrieNode parent,
            List<CommandSpec.Segment> segs,
            int index,
            DynamicBranchProxy proxy
    ) {
        CommandSpec.Segment seg = segs.get(index);
        boolean isLast = index == segs.size() - 1;
        boolean nextIsOptional = !isLast
                && segs.get(index + 1) instanceof CommandSpec.ArgSegment nextArg
                && nextArg.optional();

        if (seg instanceof CommandSpec.LiteralSegment lit) {
            for (String name : lit.allNames()) {
                TrieNode child = parent.literalChildren.computeIfAbsent(name, k -> new TrieNode());
                child.subtreeProxies.add(proxy);
                if (isLast || nextIsOptional) {
                    child.terminalProxy = proxy;
                }
                if (!isLast) {
                    insertAt(child, segs, index + 1, proxy);
                }
            }
        } else if (seg instanceof CommandSpec.ArgSegment arg) {
            String key = argDedupKey(arg);
            ArgChild holder = parent.argChildren.computeIfAbsent(key, k -> {
                TrieNode n = new TrieNode();
                return new ArgChild(arg, n);
            });
            TrieNode child = holder.node();
            child.subtreeProxies.add(proxy);
            if (isLast || nextIsOptional) {
                child.terminalProxy = proxy;
            }
            if (!isLast) {
                insertAt(child, segs, index + 1, proxy);
            }
        }
    }

    private static String argDedupKey(CommandSpec.ArgSegment arg) {
        var meta = arg.argMeta();
        double min = arg.inlineMin() != null ? arg.inlineMin()
                : (meta != null ? meta.min() : Double.NEGATIVE_INFINITY);
        double max = arg.inlineMax() != null ? arg.inlineMax()
                : (meta != null ? meta.max() : Double.POSITIVE_INFINITY);
        boolean greedy = arg.inlineGreedy() || (meta != null && meta.greedy());
        boolean quoted = meta != null && meta.quoted();
        return arg.name() + "|" + arg.type().getName() + "|" + greedy + "|" + quoted + "|" + min + "|" + max;
    }

    private static void attachChildren(
            ArgumentBuilder<CommandSourceStack, ?> parentBuilder,
            TrieNode trie,
            ArgumentRegistry argRegistry,
            int argDepth
    ) {
        for (Map.Entry<String, TrieNode> e : trie.literalChildren.entrySet()) {
            String literal = e.getKey();
            TrieNode child = e.getValue();
            LiteralArgumentBuilder<CommandSourceStack> litBuilder = new AvailableLiteralBuilder(literal);
            litBuilder.requires(requirements(child.subtreeProxies));
            if (child.terminalProxy != null) {
                DynamicBranchProxy terminal = child.terminalProxy;
                litBuilder.executes(ctx -> terminal.execute(ctx, argDepth));
            }
            attachChildren(litBuilder, child, argRegistry, argDepth);
            parentBuilder.then(litBuilder);
        }

        for (ArgChild argChild : trie.argChildren.values()) {
            CommandSpec.ArgSegment seg = argChild.segment();
            TrieNode child = argChild.node();
            ArgumentType<?> brigadierType = resolveBrigadierType(seg, argRegistry);
            RequiredArgumentBuilder<CommandSourceStack, ?> argBuilder = Commands.argument(seg.name(), brigadierType);

            List<DynamicBranchProxy> childProxies = List.copyOf(child.subtreeProxies);
            argBuilder.requires(requirements(childProxies));
            if (child.terminalProxy != null) {
                DynamicBranchProxy terminal = child.terminalProxy;
                argBuilder.executes(ctx -> terminal.execute(ctx, argDepth + 1));
            }
            argBuilder.suggests((ctx, builder) -> {
                for (DynamicBranchProxy proxy : childProxies) {
                    var suggestions = proxy.suggest(argDepth, ctx, builder);
                    if (suggestions != null) {
                        return suggestions;
                    }
                }
                return requirementsAllow(childProxies, ctx.getSource())
                        ? brigadierType.listSuggestions(ctx, builder) : builder.buildFuture();
            });
            attachChildren(argBuilder, child, argRegistry, argDepth + 1);
            parentBuilder.then(argBuilder);
        }
    }

    public static ArgumentType<?> resolveBrigadierType(CommandSpec.ArgSegment seg, ArgumentRegistry argRegistry) {
        Class<?> type = seg.type();
        if (type == String.class) {
            if (seg.inlineGreedy() || (seg.argMeta() != null && seg.argMeta().greedy())
                    || (seg.richText() != null && seg.richText().greedy())) {
                return StringArgumentType.greedyString();
            }
            if (seg.argMeta() != null && seg.argMeta().quoted()) {
                return StringArgumentType.string();
            }
            return StringArgumentType.word();
        }
        if (type == int.class || type == Integer.class) {
            int min = resolveIntBound(seg.inlineMin(), seg.argMeta() != null ? seg.argMeta().min() : Double.NEGATIVE_INFINITY, Integer.MIN_VALUE);
            int max = resolveIntBound(seg.inlineMax(), seg.argMeta() != null ? seg.argMeta().max() : Double.POSITIVE_INFINITY, Integer.MAX_VALUE);
            return IntegerArgumentType.integer(min, max);
        }
        if (type == long.class || type == Long.class) {
            long min = resolveLongBound(seg.inlineMin(), seg.argMeta() != null ? seg.argMeta().min() : Double.NEGATIVE_INFINITY, Long.MIN_VALUE);
            long max = resolveLongBound(seg.inlineMax(), seg.argMeta() != null ? seg.argMeta().max() : Double.POSITIVE_INFINITY, Long.MAX_VALUE);
            return LongArgumentType.longArg(min, max);
        }
        if (type == double.class || type == Double.class) {
            double min = resolveDoubleBound(seg.inlineMin(), seg.argMeta() != null ? seg.argMeta().min() : Double.NEGATIVE_INFINITY, -Double.MAX_VALUE);
            double max = resolveDoubleBound(seg.inlineMax(), seg.argMeta() != null ? seg.argMeta().max() : Double.POSITIVE_INFINITY, Double.MAX_VALUE);
            return DoubleArgumentType.doubleArg(min, max);
        }
        if (type == float.class || type == Float.class) {
            float min = (float) resolveDoubleBound(seg.inlineMin(), seg.argMeta() != null ? seg.argMeta().min() : Double.NEGATIVE_INFINITY, -Float.MAX_VALUE);
            float max = (float) resolveDoubleBound(seg.inlineMax(), seg.argMeta() != null ? seg.argMeta().max() : Double.POSITIVE_INFINITY, Float.MAX_VALUE);
            return FloatArgumentType.floatArg(min, max);
        }
        ArgumentTypeAdapter<?> adapter = argRegistry.resolve(type, seg.genericElementType(), seg.argMeta());
        return adapter.brigadierType();
    }

    private static int resolveIntBound(@Nullable Double inline, double ann, int fallback) {
        if (inline != null && Double.isFinite(inline)) return inline.intValue();
        if (Double.isFinite(ann)) return (int) ann;
        return fallback;
    }

    private static long resolveLongBound(@Nullable Double inline, double ann, long fallback) {
        if (inline != null && Double.isFinite(inline)) return inline.longValue();
        if (Double.isFinite(ann)) return (long) ann;
        return fallback;
    }

    private static double resolveDoubleBound(@Nullable Double inline, double ann, double fallback) {
        if (inline != null && Double.isFinite(inline)) return inline;
        if (Double.isFinite(ann)) return ann;
        return fallback;
    }

    private static Predicate<CommandSourceStack> requirements(List<DynamicBranchProxy> proxies) {
        if (proxies.size() == 1) {
            return proxies.getFirst()::testRequires;
        }
        var frozen = List.copyOf(proxies);
        return source -> requirementsAllow(frozen, source);
    }

    private static boolean requirementsAllow(List<DynamicBranchProxy> proxies, CommandSourceStack source) {
        if (proxies.size() == 1) {
            return proxies.getFirst().testRequires(source);
        }
        String firstDenied = null;
        HashSet<String> denied = null;
        for (DynamicBranchProxy proxy : proxies) {
            var target = proxy.target();
            if (target == null || !target.isAvailable(source)) {
                continue;
            }
            if (!target.hideWithoutPerm() || target.permissions().isEmpty()) {
                return true;
            }
            for (String permission : target.permissions()) {
                if (permission.equals(firstDenied) || (denied != null && denied.contains(permission))) {
                    continue;
                }
                if (target.hasPermission(source.getSender(), permission)) {
                    return true;
                }
                if (firstDenied == null) {
                    firstDenied = permission;
                    continue;
                }
                if (denied == null) {
                    denied = new HashSet<>();
                }
                denied.add(permission);
            }
        }
        return false;
    }
}
