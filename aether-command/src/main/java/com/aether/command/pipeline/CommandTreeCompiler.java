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
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
        @Nullable CommandSpec.ArgSegment argSpec;
    }

    private record ArgChild(CommandSpec.ArgSegment segment, TrieNode node) {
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

        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal(rootLiteral);
        if (explicitRootRequires != null) {
            root.requires(explicitRootRequires);
        } else if (!rootTrie.subtreeProxies.isEmpty()) {
            List<DynamicBranchProxy> all = List.copyOf(rootTrie.subtreeProxies);
            root.requires(src -> anyActiveRequires(all, src));
        }

        if (rootTrie.terminalProxy != null) {
            DynamicBranchProxy p = rootTrie.terminalProxy;
            root.executes(p::execute);
        }

        attachChildren(root, rootTrie, argRegistry);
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
            String key = arg.name() + "|" + arg.type().getName() + "|" + arg.inlineGreedy();
            ArgChild holder = parent.argChildren.computeIfAbsent(key, k -> {
                TrieNode n = new TrieNode();
                n.argSpec = arg;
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

    private static void attachChildren(
            ArgumentBuilder<CommandSourceStack, ?> parentBuilder,
            TrieNode trie,
            ArgumentRegistry argRegistry
    ) {
        for (Map.Entry<String, TrieNode> e : trie.literalChildren.entrySet()) {
            String literal = e.getKey();
            TrieNode child = e.getValue();
            LiteralArgumentBuilder<CommandSourceStack> litBuilder = Commands.literal(literal);
            List<DynamicBranchProxy> childProxies = List.copyOf(child.subtreeProxies);
            litBuilder.requires(src -> anyActiveRequires(childProxies, src));
            if (child.terminalProxy != null) {
                DynamicBranchProxy terminal = child.terminalProxy;
                litBuilder.executes(terminal::execute);
            }
            attachChildren(litBuilder, child, argRegistry);
            parentBuilder.then(litBuilder);
        }

        for (ArgChild argChild : trie.argChildren.values()) {
            CommandSpec.ArgSegment seg = argChild.segment();
            TrieNode child = argChild.node();
            ArgumentType<?> brigadierType = resolveBrigadierType(seg, argRegistry);
            RequiredArgumentBuilder<CommandSourceStack, ?> argBuilder = Commands.argument(seg.name(), brigadierType);

            List<DynamicBranchProxy> childProxies = List.copyOf(child.subtreeProxies);
            argBuilder.requires(src -> anyActiveRequires(childProxies, src));
            if (child.terminalProxy != null) {
                DynamicBranchProxy terminal = child.terminalProxy;
                argBuilder.executes(terminal::execute);
            }
            if (!childProxies.isEmpty()) {
                DynamicBranchProxy first = childProxies.getFirst();
                String argName = seg.name();
                argBuilder.suggests((ctx, builder) -> first.suggest(argName, ctx, builder));
            }
            attachChildren(argBuilder, child, argRegistry);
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

    private static boolean anyActiveRequires(List<DynamicBranchProxy> proxies, CommandSourceStack src) {
        for (int i = 0, n = proxies.size(); i < n; i++) {
            if (proxies.get(i).testRequires(src)) {
                return true;
            }
        }
        return false;
    }
}
