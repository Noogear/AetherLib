package com.aether.dialog;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * P0-10a regression test: DialogRegistry.clearLocalizedCaches() only clears instance-scoped
 * caches and never evicts other plugins' cached DialogTemplate instances.
 */
class DialogRegistryScopedReloadTest {

    @Test
    void clearLocalizedCachesDoesNotEvictGlobalTemplateCache() {
        DialogTemplate before = DialogTemplate.cached("<green>Hello {name}</green>");
        DialogRegistry registry = new DialogRegistry(null);
        registry.clearLocalizedCaches();
        DialogTemplate after = DialogTemplate.cached("<green>Hello {name}</green>");
        assertNotNull(before);
        assertSame(before, after, "Instance-scoped clearLocalizedCaches must not wipe global DialogTemplate cache");
    }
}
