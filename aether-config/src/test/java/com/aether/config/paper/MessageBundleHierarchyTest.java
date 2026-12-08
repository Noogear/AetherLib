package com.aether.config.paper;

import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class MessageBundleHierarchyTest {

    @Test
    void parentFallbackAndMountedNamespaceWorkAndUnmountCleanly() throws Exception {
        MessageBundle core = MessageBundle.inMemory(Map.of(
                "prefix", "<gray>[Core] ",
                "common.no-perm", "<red>No permission",
                "shared.key", "from-core"
        ), Locale.US, null);

        MessageBundle addon = MessageBundle.inMemory(Map.of(
                "addon.hello", "<green>Hello from addon",
                "shared.key", "from-addon"
        ), Locale.US, null);
        addon.setParent(core);

        assertEquals("from-addon", addon.raw(Locale.US, "shared.key"));
        assertEquals("<red>No permission", addon.raw(Locale.US, "common.no-perm"));
        assertTrue(addon.hasKey(Locale.US, "common.no-perm"));
        assertEquals("<gray>[Core] ", addon.prefix(Locale.US));

        AutoCloseable mount = core.mountNamespace("as_warps", addon);
        assertTrue(core.hasKey(Locale.US, "as_warps:addon.hello"));
        assertEquals("<green>Hello from addon", core.raw(Locale.US, "as_warps:addon.hello"));

        mount.close();
        assertFalse(core.hasKey(Locale.US, "as_warps:addon.hello"));
    }
}
