package com.aether.command;

import com.aether.command.annotation.Arg;
import com.aether.command.annotation.Command;
import com.aether.command.annotation.Confirm;
import com.aether.command.annotation.Cooldown;
import com.aether.command.annotation.Perm;
import com.aether.command.annotation.RichText;
import com.aether.command.annotation.Sub;
import com.aether.command.argument.ArgumentTypeAdapter;
import com.aether.command.argument.SuggestionSource;
import com.aether.command.bridge.AetherCommandBridge;
import com.aether.command.dsl.CommandSpec;
import com.aether.command.spi.CommandAbortException;
import com.aether.command.spi.CommandMessages;
import com.aether.command.spi.CommandPolicy;
import com.aether.config.core.ConfigManager;
import com.aether.config.paper.MessageBundle;
import com.aether.config.yaml.YamlFormat;
import com.aether.extension.ErrorCode;
import com.aether.extension.OperationResult;
import com.aether.text.SafeMiniMessage;
import com.aether.text.SafeProfile;
import com.aether.text.SanitizedText;
import com.aether.text.TagArgs;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.NamespacedKey;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class AetherCommandV2Test {

    record GameModeCtx(String id) {}
    record PetItem(String id, String display) {}

    @Command(name = "localized", autoHelp = true, helpPageSize = 1)
    static final class LocalizedCommand {
        @Sub(value = "give <item>", category = "admin", desc = "command.desc.give")
        void give(PetItem item) {}

        @Sub(value = "inspect", category = "admin", desc = "command.desc.inspect")
        void inspect() {}
    }

    @Test
    void bridgeResolvesAliasesExactShortAndBuiltInKeysWithoutPrefixingFragments() {
        var bundle = MessageBundle.inMemory(Map.of(
                "prefix", "[Plugin] ",
                "common.denied", "alias",
                CommandMessages.KEY_NO_PERMISSION, "exact",
                "command.no-permission", "short",
                "command.player-only", "<noprefix>player"
        ));
        var messages = AetherCommandBridge.messages(bundle, Map.of(
                CommandMessages.KEY_NO_PERMISSION, "common.denied",
                CommandMessages.KEY_PLAYER_ONLY, "missing-alias"));
        var args = TagArgs.of();
        assertEquals("alias", SafeMiniMessage.plainText(messages.render(Locale.US, CommandMessages.KEY_NO_PERMISSION, args)));
        assertEquals("exact", SafeMiniMessage.plainText(AetherCommandBridge.messages(bundle)
                .render(Locale.US, CommandMessages.KEY_NO_PERMISSION, args)));
        assertEquals("player", SafeMiniMessage.plainText(messages.render(Locale.US, CommandMessages.KEY_PLAYER_ONLY, args)));

        List<Component> inbox = new ArrayList<>();
        CommandSender sender = fakeSender("English", Set.of(), inbox, Locale.US);
        messages.send(sender, CommandMessages.KEY_NO_PERMISSION, args);
        messages.send(sender, CommandMessages.KEY_PLAYER_ONLY, args);
        messages.send(sender, CommandMessages.KEY_DISABLED, args);
        assertEquals(List.of("[Plugin] alias", "player", "[Plugin] This subcommand has been disabled by the server administrator."),
                inbox.stream().map(SafeMiniMessage::plainText).toList());
    }

    @Test
    void registeredHelpAndCustomArgumentUseSenderLocaleAndReloadedCatalog(@TempDir Path lang) throws Exception {
        Files.writeString(lang.resolve("en_US.yml"), """
                prefix: '[Demo] '
                command:
                  invalid-item: 'Unknown item <item>'
                  help-entry: "<btn_suggest:'/<root> <literal> '><usage></btn_suggest> [<category>] <desc>"
                  desc:
                    give: Give a pet
                    inspect: Inspect a pet
                  category:
                    admin: Administration
                """);
        Path chinese = lang.resolve("zh_CN.yml");
        Files.writeString(chinese, """
                prefix: '[演示] '
                command:
                  invalid-item: '未知物品 <item>'
                  desc:
                    give: 给予宠物
                    inspect: 查看宠物
                  category:
                    admin: 管理
                """);
        var bundle = MessageBundle.builder(ConfigManager.builder().format(YamlFormat.create()).build(), lang).load();
        var commands = AetherCommands.builder(null).messages(AetherCommandBridge.messages(bundle)).build();
        commands.types().register(PetItem.class, ArgumentTypeAdapter.wordBuilder(PetItem.class)
                .onInvalidKey("command.invalid-item", "item").build());
        commands.register("tests", new LocalizedCommand());
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        dispatcher.getRoot().addChild(commands.buildRootNode("root:localized").orElseThrow());

        for (Locale locale : List.of(Locale.US, Locale.SIMPLIFIED_CHINESE)) {
            boolean zh = locale.equals(Locale.SIMPLIFIED_CHINESE);
            List<Component> inbox = new ArrayList<>();
            var source = fakeSource(fakeSender(locale.toLanguageTag(), Set.of(), inbox, locale));
            dispatcher.execute("localized help 1 admin", source);
            assertEquals(3, inbox.size());
            assertTrue(SafeMiniMessage.plainText(inbox.getFirst()).contains(zh ? "命令帮助" : "Help"));
            assertTrue(SafeMiniMessage.plainText(inbox.get(1)).contains(zh ? "给予宠物" : "[Administration] Give a pet"));
            assertEquals(ClickEvent.suggestCommand("/localized give "), findClick(inbox.get(1)));
            assertEquals(ClickEvent.runCommand("/localized help 2 admin"), findClick(inbox.getLast()));
            assertFalse(inbox.stream().map(SafeMiniMessage::plainText).anyMatch(s -> s.contains("[Demo]") || s.contains("[演示]")));
            assertEquals(zh ? "未知物品 missing" : "Unknown item missing", assertThrows(CommandSyntaxException.class,
                    () -> dispatcher.execute("localized give missing", source)).getRawMessage().getString());
        }

        Files.writeString(chinese, Files.readString(chinese).replace("未知物品", "重载后找不到物品"));
        bundle.reload();
        var source = fakeSource(fakeSender("Chinese", Set.of(), new ArrayList<>(), Locale.SIMPLIFIED_CHINESE));
        assertEquals("重载后找不到物品 missing", assertThrows(CommandSyntaxException.class,
                () -> dispatcher.execute("localized give missing", source)).getRawMessage().getString());
    }

    private static ClickEvent findClick(Component component) {
        if (component.clickEvent() != null) {
            return component.clickEvent();
        }
        return component.children().stream().map(AetherCommandV2Test::findClick)
                .filter(java.util.Objects::nonNull).findFirst().orElse(null);
    }

    @Command(name = "${cmd.primary}", aliases = {"${cmd.aliases}"}, autoHelp = true)
    static final class DemoCommand {
        final List<String> calls = new ArrayList<>();

        @Sub("give <item> [level] [amount]")
        @Perm("demo.give")
        Reply give(
                CommandSender sender,
                PetItem item,
                @Arg(def = "1", min = 1, max = 100) int level,
                @Arg(def = "1", min = 1, max = 64) int amount
        ) {
            calls.add("give:" + item.id() + ":" + level + ":" + amount);
            return Reply.raw("<ok>Gave <amount>x <item> Lv.<level>", "amount", amount, "item", item.display(), "level", level);
        }

        @Sub("rename <name...>")
        @Perm("demo.rename")
        Reply rename(
                CommandSender sender,
                @RichText(profile = SafeProfile.SAFE_USER, colorPermission = "demo.rename.color", minVisible = 2, maxVisible = 48, maxRaw = 128)
                SanitizedText name
        ) {
            calls.add("rename:" + name.plain() + "|" + (name.component().clickEvent() == null));
            return Reply.component(name.component());
        }

        @Sub("delete")
        @Perm("demo.delete")
        @Confirm(timeoutSeconds = 15, preferDialog = false)
        Reply delete(CommandSender sender) {
            calls.add("deleted");
            return Reply.raw("<ok>Deleted!");
        }

        @Sub("ping")
        @Perm("demo.ping")
        @Cooldown(value = "10s", bypass = "demo.bypass")
        Reply ping(CommandSender sender) {
            calls.add("pong");
            return Reply.raw("<ok>Pong!");
        }

        @Sub("failop")
        @Perm("demo.failop")
        OperationResult<Void> failOp(CommandSender sender) {
            return OperationResult.fail(ErrorCode.of("demo", "not_allowed"), "target", "island");
        }
    }

    static final class AddonWarps {
        final List<String> calls = new ArrayList<>();

        @Sub(value = "warp <name>", category = "teleport", desc = "Teleport to warp")
        @Perm("sky.warp")
        void warp(CommandSender sender, GameModeCtx gm, String name) {
            calls.add(gm.id() + ":warp:" + name);
        }

        @Sub(value = "addon info <id>", category = "admin")
        @Perm("sky.admin")
        void addonInfo(CommandSender sender, String id) {
            calls.add("info:" + id);
        }

        @Sub(value = "addon reload <id>", category = "admin")
        @Perm("sky.admin")
        void addonReload(CommandSender sender, String id) {
            calls.add("reload:" + id);
        }
    }

    @Test
    void annotationFrontendHandlesOptionalArgsRichTextConfirmCooldownAndAutoPermissions() throws Exception {
        AetherCommands cmds = AetherCommands.builder(null)
                .build()
                .property("cmd.primary", "demo")
                .listProperty("cmd.aliases", List.of("dm"))
                .resultRenderer(AetherCommandBridge.operationResults());

        cmds.types().registerWord(PetItem.class,
                id -> "cat".equals(id) ? new PetItem("cat", "Fluffy Cat") : null, null);

        DemoCommand demo = new DemoCommand();
        cmds.register("core", demo);

        LiteralCommandNode<CommandSourceStack> root = cmds.buildRootNode("root:demo").orElseThrow();
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        dispatcher.getRoot().addChild(root);

        // 1. Auto bottom-up root permission OR aggregation
        List<Component> noPermInbox = new ArrayList<>();
        CommandSourceStack guest = fakeSource(fakeSender("Guest", Set.of(), noPermInbox));
        assertFalse(root.canUse(guest));

        List<Component> inbox = new ArrayList<>();
        CommandSourceStack admin = fakeSource(fakeSender("Admin",
                Set.of("demo.give", "demo.rename", "demo.rename.color", "demo.delete", "demo.ping", "demo.failop"), inbox));
        assertTrue(root.canUse(admin));

        // 2. Optional parameter expansion (1, 2, and 3 args all work!)
        assertEquals(1, dispatcher.execute("demo give cat", admin));
        assertEquals(1, dispatcher.execute("demo give cat 5", admin));
        assertEquals(1, dispatcher.execute("demo give cat 5 12", admin));
        assertEquals(List.of("give:cat:1:1", "give:cat:5:1", "give:cat:5:12"), demo.calls);

        // 3. @RichText security sanitization (allows <green> color, blocks <click> event even with color permission)
        assertEquals(1, dispatcher.execute("demo rename <green><click:run_command:'/op me'>Kitty</click></green>", admin));
        String renameCall = demo.calls.getLast();
        assertTrue(renameCall.endsWith("|true"), "Click event must be blocked: " + renameCall);
        assertFalse(renameCall.contains("<green>"), "Allowed <green> tag should be parsed: " + renameCall);
        assertTrue(renameCall.contains("Kitty"), "Visible text should remain: " + renameCall);

        // 4. @RichText visible & raw length validation aborts cleanly
        assertEquals(0, dispatcher.execute("demo rename <green>a</green>", admin));
        assertEquals(0, dispatcher.execute("demo rename " + "<red>".repeat(40) + "ok", admin));

        // 5. @Confirm two-step execution
        assertEquals(1, dispatcher.execute("demo delete", admin));
        assertFalse(demo.calls.contains("deleted")); // First call arms confirmation
        assertEquals(1, dispatcher.execute("demo delete", admin));
        assertTrue(demo.calls.contains("deleted")); // Second call executes

        // 6. @Cooldown blocks rapid repeat
        assertEquals(1, dispatcher.execute("demo ping", admin));
        assertEquals(0, dispatcher.execute("demo ping", admin));

        // 7. OperationResult auto-renderer
        assertEquals(0, dispatcher.execute("demo failop", admin));

        // 8. Auto-generated interactive help
        int beforeHelp = inbox.size();
        assertEquals(1, dispatcher.execute("demo help", admin));
        assertTrue(inbox.size() > beforeHelp);
    }

    @Test
    void multiSlotHotUnloadSeversProxyReferencesAndSupportsInPlaceReloadSwap() throws Exception {
        AetherCommands cmds = AetherCommands.create(null);
        cmds.registerContext(GameModeCtx.class, ctx -> {
            throw CommandAbortException.key("missing.gm");
        });

        cmds.defineRootSlot("gm:classic", "is", List.of("island"), "Skyblock", null, true, 8, "as-skyblock",
                Map.of(GameModeCtx.class, new GameModeCtx("classic")));

        AddonWarps warpsV1 = new AddonWarps();
        RegistrationHandle handle = cmds.attachToSlots(slot -> slot.startsWith("gm:"), "as-warps", warpsV1);

        LiteralCommandNode<CommandSourceStack> root = cmds.buildRootNode("gm:classic").orElseThrow();
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        dispatcher.getRoot().addChild(root);

        List<Component> inbox = new ArrayList<>();
        CommandSourceStack player = fakeSource(fakeSender("Steve", Set.of("sky.warp", "sky.admin"), inbox));

        // Shared prefix merge: addon info & addon reload both mounted under 'addon'
        assertEquals(1, dispatcher.execute("is warp spawn", player));
        assertEquals(1, dispatcher.execute("is addon info warps", player));
        assertEquals(1, dispatcher.execute("is addon reload warps", player));
        assertEquals(List.of("classic:warp:spawn", "info:warps", "reload:warps"), warpsV1.calls);

        // Hot-unload via unregisterOwner -> proxy detached, node immediately hidden & unexecutable
        assertEquals(3, cmds.unregisterOwner("as-warps"));
        assertFalse(root.getChild("warp").canUse(player));
        assertEquals(0, cmds.helpEntries("gm:classic", player.getSender(), null).size());

        // Hot-reload same subcommand in place (zero restart!) -> DynamicBranchProxy swaps atomically
        AddonWarps warpsV2 = new AddonWarps();
        cmds.attachToSlots(slot -> slot.startsWith("gm:"), "as-warps", warpsV2);
        assertTrue(root.getChild("warp").canUse(player));
        assertEquals(1, dispatcher.execute("is warp market", player));
        assertEquals(List.of("classic:warp:market"), warpsV2.calls);

        // Policy live subcommand disable
        cmds.policy(new CommandPolicy() {
            @Override
            public boolean isSubcommandDisabled(String rootSlotOrName, String subPath) {
                return "warp/{name}".equals(subPath);
            }
        });
        assertFalse(root.getChild("warp").canUse(player));
        handle.close(); // idempotent
    }

    @Test
    void routeDslSupportsInlineRangesAndAliases() throws Exception {
        AetherCommands cmds = AetherCommands.create(null);
        List<String> out = new ArrayList<>();
        cmds.defineRootSlot("admin", "asky", List.of(), "Admin", null, true, 8, "core", Map.of());
        cmds.attachSpec("admin", CommandSpec.route("radius|rad <size:int=1..512>")
                .perm("asky.radius")
                .execVoid(ctx -> out.add("rad:" + ctx.arg("size"))));

        LiteralCommandNode<CommandSourceStack> root = cmds.buildRootNode("admin").orElseThrow();
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        dispatcher.getRoot().addChild(root);

        CommandSourceStack op = fakeSource(fakeSender("Op", Set.of("asky.radius"), new ArrayList<>()));
        assertEquals(1, dispatcher.execute("asky radius 128", op));
        assertEquals(1, dispatcher.execute("asky rad 64", op));
        assertEquals(List.of("rad:128", "rad:64"), out);
    }

    @Perm({"test.first", "test.second"})
    static final class OptionalCommands {
        final List<String> calls = new ArrayList<>();

        @Sub("toggle")
        void toggle(@Arg(optional = true) String mode) {
            calls.add(mode == null ? "toggle" : mode);
        }

        @Sub(value = "inspect <key>", hidden = true)
        void inspect(CommandContext ctx, NamespacedKey key) {
            ctx.confirm(15, "command.confirm-delete", true, () -> calls.add(key.asString()));
        }
    }

    @Test
    void hiddenBranchesKeepTheirPermissionsAndOptionalArgumentsCompileToBothTerminals() throws Exception {
        var commands = AetherCommands.create(null);
        commands.defineRootSlot("demo", "demo", List.of(), null, null, true, 8, "core", Map.of());
        var group = new OptionalCommands();
        commands.attachToSlot("demo", "example", group);
        var root = commands.buildRootNode("demo").orElseThrow();
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        dispatcher.getRoot().addChild(root);

        var denied = fakeSource(fakeSender("Denied", Set.of(), new ArrayList<>()));
        assertFalse(root.canUse(denied));
        assertTrue(commands.helpEntries("demo", denied.getSender(), null).isEmpty());
        var allowed = fakeSource(fakeSender("Allowed", Set.of("test.second"), new ArrayList<>()));
        assertTrue(root.canUse(allowed));
        assertEquals(List.of("toggle"), commands.helpEntries("demo", allowed.getSender(), null)
                .stream().map(meta -> meta.literal()).toList());
        dispatcher.execute("demo toggle", allowed);
        dispatcher.execute("demo toggle on", allowed);
        dispatcher.execute("demo inspect minecraft:plains", allowed);
        assertEquals(List.of("toggle", "on"), group.calls);
        dispatcher.execute("demo inspect minecraft:plains", allowed);
        dispatcher.execute("demo inspect plains", allowed);
        dispatcher.execute("demo inspect plains", allowed);
        assertEquals(List.of("toggle", "on", "minecraft:plains", "minecraft:plains"), group.calls);
        assertThrows(IllegalArgumentException.class, () -> CommandSpec.route("bad [optional] <required>"));
    }

    @Test
    void sharedSuggestionsUseAnActiveBranchAndOwnerCleanupInvalidatesHelpAndDependencies() throws Exception {
        var commands = AetherCommands.create(null);
        commands.defineRootSlot("demo", "demo", List.of(), null, null, true, 8, "core", Map.of());
        commands.registerType("first", PetItem.class, ArgumentTypeAdapter.wordBuilder(PetItem.class)
                .parse(name -> new PetItem(name, name)).build());
        commands.registerSuggester("first", "first", SuggestionSource.staticStrings("first"));
        commands.registerContext("first", GameModeCtx.class, ctx -> new GameModeCtx("first"));
        commands.attachSpec("demo", CommandSpec.route("shared <name> one").owner("first")
                .suggest("name", commands.types().suggester("first")).exec(ctx -> 1));
        commands.attachSpec("demo", CommandSpec.route("shared <name> two").owner("second")
                .suggest("name", SuggestionSource.staticStrings("second"))
                .exec(ctx -> ctx.context(GameModeCtx.class) == null ? 2 : 1));
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        dispatcher.getRoot().addChild(commands.buildRootNode("demo").orElseThrow());
        var source = fakeSource(fakeSender("Player", Set.of(), new ArrayList<>()));

        assertEquals(2, commands.helpPage("demo", source.getSender(), 1, 8, null).totalEntries());
        assertEquals(List.of("first"), completions(dispatcher, source, "demo shared "));
        assertEquals(1, dispatcher.execute("demo shared test two", source));
        assertEquals(4, commands.unregisterOwner("first"));
        assertNull(commands.types().suggester("first"));
        assertThrows(IllegalArgumentException.class, () -> commands.types().resolve(PetItem.class, null, null));
        assertThrows(CommandSyntaxException.class, () -> dispatcher.execute("demo shared test one", source));
        assertEquals(2, dispatcher.execute("demo shared test two", source));
        assertEquals(List.of("second"), completions(dispatcher, source, "demo shared "));
        assertEquals(1, commands.helpPage("demo", source.getSender(), 1, 8, null).totalEntries());

        commands.attachSpec("demo", CommandSpec.route("shared <name> one").owner("first")
                .category("reloaded").suggest("name", SuggestionSource.staticStrings("new")).exec(ctx -> 3));
        assertEquals(3, dispatcher.execute("demo shared test one", source));
        assertEquals(List.of("new"), completions(dispatcher, source, "demo shared "));
        assertEquals(2, commands.helpPage("demo", source.getSender(), 1, 8, null).totalEntries());
        assertEquals(1, commands.helpPage("demo", source.getSender(), 1, 8, "reloaded").totalEntries());

        // Late suggester registration after command tree build rebinds matching proxies live
        commands.attachToSlot("demo", "late", new Object() {
            @Sub("late <item>")
            void late(@Arg(suggest = "late:items") String item) {}
        });
        var lateDispatcher = new CommandDispatcher<CommandSourceStack>();
        lateDispatcher.getRoot().addChild(commands.buildRootNode("demo").orElseThrow());
        assertEquals(List.of(), completions(lateDispatcher, source, "demo late "));
        var lateHandle = commands.registerSuggester("late", "late:items", SuggestionSource.staticStrings("alpha", "beta"));
        assertEquals(List.of("alpha", "beta"), completions(lateDispatcher, source, "demo late "));
        lateHandle.close();
        assertEquals(List.of(), completions(lateDispatcher, source, "demo late "));
    }

    @Test
    void nativeConfirmationUsesLocalizedFragmentsAndReleasesPendingActionsOnUnload() throws Exception {
        Plugin plugin = (Plugin) Proxy.newProxyInstance(Plugin.class.getClassLoader(),
                new Class<?>[]{Plugin.class}, (proxy, method, args) -> null);
        var bundle = MessageBundle.inMemory(Map.of("command.confirm-delete", "永久删除当前空岛"), "[Sky] ");
        List<Component> inbox = new ArrayList<>();
        var sender = fakeSender("Chinese", Set.of("test.first"), inbox, Locale.SIMPLIFIED_CHINESE);
        var callback = new AtomicReference<Runnable>();
        var commands = AetherCommands.builder(plugin).messages(AetherCommandBridge.messages(bundle))
                .confirmUi((owner, player, title, body, yes, no, timeout, action) -> {
                    assertEquals(List.of("高危操作确认", "永久删除当前空岛", "确认执行", "取消"),
                            List.of(title, body, yes, no).stream().map(SafeMiniMessage::plainText).toList());
                    callback.set(action);
                    return true;
                }).build();
        commands.defineRootSlot("demo", "demo", List.of(), null, null, true, 8, "core", Map.of());
        var group = new OptionalCommands();
        commands.attachToSlot("demo", "example", group);
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        dispatcher.getRoot().addChild(commands.buildRootNode("demo").orElseThrow());
        var source = fakeSource(sender);

        dispatcher.execute("demo inspect plains", source);
        dispatcher.execute("demo inspect plains", source);
        callback.get().run();
        assertEquals(List.of("minecraft:plains"), group.calls);
        assertTrue(inbox.isEmpty());

        dispatcher.execute("demo inspect forest", source);
        commands.unregisterOwner("example");
        callback.get().run();
        assertEquals(List.of("minecraft:plains"), group.calls);
    }

    private static final class PermissionCommands {
        @Sub("fly")
        @Perm(value = "demo.fly", def = org.bukkit.permissions.PermissionDefault.FALSE, bundles = "demo.perks",
                hideWithoutPerm = false, description = "Island flight")
        public int fly() { return 7; }

        @Sub("admin")
        @Perm("demo.admin")
        public int admin() { return 7; }
    }

    @Test
    void marksKnownPlayerCommandsAsDeniedWhileHidingStaffCommandsAndRegistersMetadataOnce() throws Exception {
        var registered = new java.util.HashMap<String, org.bukkit.permissions.Permission>();
        var manager = (org.bukkit.plugin.PluginManager) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{org.bukkit.plugin.PluginManager.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getPermission" -> registered.get(args[0]);
                    case "addPermission" -> {
                        var permission = (org.bukkit.permissions.Permission) args[0];
                        assertNull(registered.put(permission.getName(), permission));
                        yield null;
                    }
                    default -> null;
                });
        var server = (org.bukkit.Server) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{org.bukkit.Server.class}, (proxy, method, args) -> manager);
        var plugin = (Plugin) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Plugin.class}, (proxy, method, args) -> method.getName().equals("getServer") ? server : null);
        var messages = MessageBundle.inMemory(Map.of("command.no-permission", "denied <permission>"));
        var commands = AetherCommands.builder(plugin).messages(AetherCommandBridge.messages(messages)).build();
        commands.defineRootSlot("demo", "demo", List.of(), null, null, false, 8, "core", Map.of());
        commands.attachToSlot("demo", "first", new PermissionCommands());
        commands.attachToSlot("demo", "second", new PermissionCommands());
        assertEquals(org.bukkit.permissions.PermissionDefault.FALSE, registered.get("demo.fly").getDefault());
        assertEquals("Island flight", registered.get("demo.fly").getDescription());
        assertEquals(Map.of("demo.fly", true), registered.get("demo.perks").getChildren());

        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        dispatcher.getRoot().addChild(commands.buildRootNode("demo").orElseThrow());
        var inbox = new ArrayList<Component>();
        var guest = fakeSource(fakeSender("Guest", Set.of(), inbox, Locale.US));
        assertEquals(0, dispatcher.execute("demo fly", guest));
        assertEquals(List.of("denied demo.fly"), inbox.stream().map(SafeMiniMessage::plainText).toList());
        assertThrows(com.mojang.brigadier.exceptions.CommandSyntaxException.class,
                () -> dispatcher.execute("demo admin", guest));
        assertEquals(7, dispatcher.execute("demo fly",
                fakeSource(fakeSender("VIP", Set.of("demo.fly"), new ArrayList<>()))));
    }

    @Test
    void permissionHandleAttachesToExistingBundlesAndCleansUpOnCloseWithoutRemovingHostBundles() throws Exception {
        var registered = new java.util.HashMap<String, org.bukkit.permissions.Permission>();
        var hostBundle = new org.bukkit.permissions.Permission("host.bundle.player",
                org.bukkit.permissions.PermissionDefault.TRUE, new java.util.LinkedHashMap<>(Map.of("host.core", true)));
        registered.put(hostBundle.getName(), hostBundle);
        var recalculated = new ArrayList<String>();
        var manager = (org.bukkit.plugin.PluginManager) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{org.bukkit.plugin.PluginManager.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getPermission" -> registered.get(args[0]);
                    case "addPermission" -> {
                        var p = (org.bukkit.permissions.Permission) args[0];
                        assertNull(registered.put(p.getName(), p));
                        yield null;
                    }
                    case "removePermission" -> {
                        if (args[0] instanceof org.bukkit.permissions.Permission p) {
                            registered.remove(p.getName(), p);
                        } else if (args[0] instanceof String name) {
                            registered.remove(name);
                        }
                        yield null;
                    }
                    case "recalculatePermissionDefaults" -> {
                        recalculated.add(((org.bukkit.permissions.Permission) args[0]).getName());
                        yield null;
                    }
                    default -> null;
                });

        AutoCloseable addonLeaf = AetherCommands.registerPermissionHandle(
                manager, "addon.use", org.bukkit.permissions.PermissionDefault.FALSE,
                "Use addon", Map.of("addon.sub", true), List.of("host.bundle.player", "addon.dynamic.bundle"));
        AutoCloseable existingAugment = AetherCommands.registerPermissionHandle(
                manager, "host.bundle.player", org.bukkit.permissions.PermissionDefault.TRUE,
                "", Map.of("addon.extra", true), List.of());

        assertNotNull(registered.get("addon.use"));
        assertEquals(Map.of("addon.sub", true), registered.get("addon.use").getChildren());
        assertEquals(Boolean.TRUE, hostBundle.getChildren().get("addon.use"));
        assertEquals(Boolean.TRUE, hostBundle.getChildren().get("addon.extra"));
        assertEquals(Map.of("addon.use", true), registered.get("addon.dynamic.bundle").getChildren());
        assertTrue(recalculated.contains("host.bundle.player"));

        existingAugment.close();
        assertNotNull(registered.get("host.bundle.player"));
        assertFalse(hostBundle.getChildren().containsKey("addon.extra"));
        assertEquals(Boolean.TRUE, hostBundle.getChildren().get("host.core"));

        addonLeaf.close();
        assertNull(registered.get("addon.use"));
        assertNull(registered.get("addon.dynamic.bundle"));
        assertNotNull(registered.get("host.bundle.player"));
        assertEquals(Map.of("host.core", true), hostBundle.getChildren());
    }

    private static List<String> completions(CommandDispatcher<CommandSourceStack> dispatcher,
                                            CommandSourceStack source, String input) {
        return dispatcher.getCompletionSuggestions(dispatcher.parse(input, source)).join()
                .getList().stream().map(suggestion -> suggestion.getText()).toList();
    }

    private static CommandSourceStack fakeSource(CommandSender sender) {
        return (CommandSourceStack) Proxy.newProxyInstance(
                CommandSourceStack.class.getClassLoader(),
                new Class<?>[]{CommandSourceStack.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getSender" -> sender;
                    case "getExecutor" -> sender instanceof Player p ? p : null;
                    default -> null;
                }
        );
    }

    private static CommandSender fakeSender(String name, Set<String> perms, List<Component> inbox) {
        Set<String> permSet = new HashSet<>(perms);
        return fakeSender(name, permSet, inbox, Locale.SIMPLIFIED_CHINESE);
    }

    private static CommandSender fakeSender(String name, Set<String> permSet, List<Component> inbox, Locale locale) {
        UUID uid = UUID.nameUUIDFromBytes(name.getBytes());
        return (CommandSender) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> name;
                    case "getUniqueId" -> uid;
                    case "locale" -> locale;
                    case "hasPermission" -> args != null && args.length > 0 && permSet.contains(String.valueOf(args[0]));
                    case "sendMessage" -> {
                        if (args != null && args.length > 0 && args[0] instanceof Component c) {
                            inbox.add(c);
                        }
                        yield null;
                    }
                    case "isOnline" -> true;
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "toString" -> "FakePlayer(" + name + ")";
                    default -> {
                        Class<?> rt = method.getReturnType();
                        if (rt == boolean.class) yield false;
                        if (rt == int.class) yield 0;
                        if (rt == long.class) yield 0L;
                        yield null;
                    }
                }
        );
    }
}
