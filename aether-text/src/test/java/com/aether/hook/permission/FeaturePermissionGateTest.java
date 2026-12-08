package com.aether.hook.permission;

import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class FeaturePermissionGateTest {

    @Test
    void enforcesBypassFeatureNodesAndFallback() {
        Player basic = playerWithPerms(Set.of("myplugin.feature.autosell"));
        Player admin = playerWithPerms(Set.of("myplugin.admin"));
        Player none = playerWithPerms(Set.of());

        FeaturePermissionGate enforced = new FeaturePermissionGate(
                true,
                "myplugin.admin",
                Map.of("autosell", "myplugin.feature.autosell", "pickup", "myplugin.feature.pickup")
        );

        assertFalse(enforced.allows(null, "autosell"));
        assertTrue(enforced.allows(basic, "autosell"));
        assertFalse(enforced.allows(basic, "pickup"));
        assertTrue(enforced.allows(admin, "pickup"));
        assertFalse(enforced.allows(none, "autosell"));
        assertTrue(enforced.allows(none, "unmapped-open-feature"));
        assertEquals("fallback.node", enforced.nodeFor("missing", "fallback.node"));
        assertFalse(enforced.allowsNode(none, "explicit.node"));
        assertTrue(FeaturePermissionGate.ALLOW_ALL.allowsNode(none, "explicit.node"));
    }

    private static Player playerWithPerms(Set<String> perms) {
        return (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[] {Player.class},
                (proxy, method, args) -> {
                    if ("hasPermission".equals(method.getName()) && args != null && args.length == 1 && args[0] instanceof String s) {
                        return perms.contains(s);
                    }
                    return false;
                }
        );
    }
}
