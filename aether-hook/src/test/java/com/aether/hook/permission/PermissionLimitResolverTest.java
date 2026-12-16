package com.aether.hook.permission;

import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PermissionLimitResolverTest {

    @Test
    void parsesUnlimitedIntAndDoubleMultiplierPermissions() {
        UUID id = UUID.randomUUID();
        Player player = mockPlayer(id, List.of(
                "aether.limit.unlimited",
                "aether.mult.1_75",
                "aether.mult.1_25"
        ));

        assertEquals(Integer.MAX_VALUE, PermissionLimitResolver.parseHighestPrefixLimit(player, "aether.limit.", 3));
        PermissionLimitResolver resolver = new PermissionLimitResolver(5_000L);
        assertEquals(Integer.MAX_VALUE, resolver.resolveMaxLimit(player, "cap", null, "aether.limit.", Map.of(), 3));
        Player numeric = mockPlayer(UUID.randomUUID(), List.of("aether.limit.12", "aether.limit.7"));
        assertEquals(12, resolver.resolveMaxLimit(numeric, "cap", null, "aether.limit.", Map.of(), 3));
    }

    @Test
    void allowsFeatureEnforcesBypassAndNodes() {
        Player basic = mockPlayer(UUID.randomUUID(), List.of("myplugin.feature.autosell"));
        Player admin = mockPlayer(UUID.randomUUID(), List.of("myplugin.admin"));
        Player none = mockPlayer(UUID.randomUUID(), List.of());

        assertFalse(UnifiedPermissionService.allowsFeature(null, true, "myplugin.admin", "myplugin.feature.autosell"));
        assertTrue(UnifiedPermissionService.allowsFeature(basic, true, "myplugin.admin", "myplugin.feature.autosell"));
        assertFalse(UnifiedPermissionService.allowsFeature(basic, true, "myplugin.admin", "myplugin.feature.pickup"));
        assertTrue(UnifiedPermissionService.allowsFeature(admin, true, "myplugin.admin", "myplugin.feature.pickup"));
        assertFalse(UnifiedPermissionService.allowsFeature(none, true, "myplugin.admin", "myplugin.feature.autosell"));
        assertTrue(UnifiedPermissionService.allowsFeature(none, true, "myplugin.admin", null));
        assertTrue(UnifiedPermissionService.allowsFeature(none, false, "myplugin.admin", "explicit.node"));
    }

    private static Player mockPlayer(UUID id, List<String> perms) {
        java.util.Set<PermissionAttachmentInfo> infos = new java.util.HashSet<>();
        Player player = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getEffectivePermissions" -> infos;
                    case "hasPermission" -> args != null && args.length == 1 && perms.contains(String.valueOf(args[0]));
                    default -> null;
                }
        );
        for (String p : perms) {
            infos.add(new PermissionAttachmentInfo(player, p, null, true));
        }
        return player;
    }
}
