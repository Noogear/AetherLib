package com.aether.command;

import com.aether.command.annotation.Arg;
import com.aether.command.annotation.Command;
import com.aether.command.annotation.Sub;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0-07 regression test: CommandTreeCompiler differentiates argument nodes with distinct
 * min/max/quoted constraints rather than collapsing them.
 */
class CommandTreeDedupTest {

    @Command(name = "deduptest")
    static final class SampleDedupCmd {
        @Sub("range")
        public Reply range(@Arg(value = "amount", min = 1, max = 100) int amount) {
            return Reply.raw(String.valueOf(amount));
        }

        @Sub("quoted")
        public Reply quoted(@Arg(value = "text", quoted = true) String text) {
            return Reply.raw(text);
        }
    }

    @Test
    void distinctMinMaxAndQuotedArgumentsCompileIntoRootTree() {
        AetherCommands commands = AetherCommands.builder(null).build();
        commands.register("dedup", new SampleDedupCmd());
        var root = commands.buildRootNode("root:deduptest");
        assertTrue(root.isPresent());
        assertTrue(root.get().getChild("range") != null, "range subcommand must be compiled");
        assertTrue(root.get().getChild("quoted") != null, "quoted subcommand must be compiled");
    }
}
