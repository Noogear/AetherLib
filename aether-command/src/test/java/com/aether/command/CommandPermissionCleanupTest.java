package com.aether.command;

import com.aether.command.annotation.Command;
import com.aether.command.annotation.Sub;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0-07 regression test: dynamic command registration binds and detaches permission handles cleanly
 * when an owner is unregistered.
 */
class CommandPermissionCleanupTest {

    @Command(name = "permtest", permission = "aether.permtest.use")
    static final class SampleCmd {
        @Sub("ping")
        public Reply ping() {
            return Reply.raw("pong");
        }
    }

    @Test
    void unregisterOwnerDetachesAttachmentsAndPermissionsCleanly() {
        AetherCommands commands = AetherCommands.builder(null).build();
        commands.register("owner-a", new SampleCmd());
        assertNotNull(commands.buildRootNode("root:permtest").orElse(null));
        int detached = commands.unregisterOwner("owner-a");
        assertTrue(detached >= 1, "Unregistering owner must detach all bound command attachments");
        assertEquals(0, commands.unregisterOwner("owner-a"), "Second unregister must find zero residual attachments");
    }
}
