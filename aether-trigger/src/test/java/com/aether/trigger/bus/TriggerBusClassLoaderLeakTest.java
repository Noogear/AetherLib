package com.aether.trigger.bus;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0-10b regression test: TriggerBus.DispatchState must be static final so Folia worker ThreadLocals
 * never retain a hidden enclosing reference to an unloaded TriggerBus / PluginClassLoader.
 */
class TriggerBusClassLoaderLeakTest {

    @Test
    void dispatchStateIsStaticFinalWithoutEnclosingReference() throws Exception {
        Class<?> nested = null;
        for (Class<?> cls : TriggerSignalDispatcher.class.getDeclaredClasses()) {
            if ("DispatchState".equals(cls.getSimpleName())) {
                nested = cls;
                break;
            }
        }
        assertNotNull(nested, "TriggerSignalDispatcher.DispatchState must exist");
        int mods = nested.getModifiers();
        assertTrue(Modifier.isStatic(mods), "DispatchState must be static to prevent classloader leaks");
        assertTrue(Modifier.isFinal(mods), "DispatchState should be final");
        for (var field : nested.getDeclaredFields()) {
            assertTrue(!field.getName().startsWith("this$"),
                    "DispatchState must not hold synthetic enclosing reference: " + field.getName());
        }
    }
}
