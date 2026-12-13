package com.aether.command;

import com.aether.command.annotation.Command;
import com.aether.command.annotation.Confirm;
import com.aether.command.annotation.Cooldown;
import com.aether.command.annotation.Sub;
import com.mojang.brigadier.CommandDispatcher;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CommandConfirmCooldownOrderTest {

    @Command(name = "danger")
    static final class DangerCommand {
        final AtomicInteger executions = new AtomicInteger();

        @Sub("wipe")
        @Confirm(timeoutSeconds = 15)
        @Cooldown("30s")
        Reply wipe(CommandSender sender) {
            executions.incrementAndGet();
            return Reply.raw("<ok>Wiped");
        }
    }

    @Test
    void confirmGateRunsBeforeCooldownConsumption() throws Exception {
        var cmd = new DangerCommand();
        var commands = AetherCommands.builder(null).build();
        commands.register(cmd);
        var dispatcher = new CommandDispatcher<CommandSourceStack>();
        dispatcher.getRoot().addChild(commands.buildRootNode("root:danger").orElseThrow());

        List<Component> inbox = new ArrayList<>();
        UUID uid = UUID.randomUUID();
        CommandSender sender = (CommandSender) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getName" -> "Tester";
                    case "getUniqueId" -> uid;
                    case "locale" -> Locale.US;
                    case "hasPermission" -> true;
                    case "isOnline" -> true;
                    case "sendMessage" -> {
                        if (args != null && args.length > 0 && args[0] instanceof Component c) inbox.add(c);
                        yield null;
                    }
                    default -> method.getReturnType() == boolean.class ? false : null;
                }
        );
        CommandSourceStack source = (CommandSourceStack) Proxy.newProxyInstance(
                CommandSourceStack.class.getClassLoader(),
                new Class<?>[]{CommandSourceStack.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getSender" -> sender;
                    case "getExecutor" -> sender;
                    default -> null;
                }
        );

        // First call requests confirmation (must NOT consume cooldown!)
        dispatcher.execute("danger wipe", source);
        assertEquals(0, cmd.executions.get());

        // Second call confirms and executes (must NOT be blocked by own cooldown!)
        dispatcher.execute("danger wipe", source);
        assertEquals(1, cmd.executions.get());

        // Third call after confirmed execution must now be blocked by cooldown (after confirm or immediately on confirmed execution)
        dispatcher.execute("danger wipe", source);
        dispatcher.execute("danger wipe", source);
        assertEquals(1, cmd.executions.get());
    }
}
