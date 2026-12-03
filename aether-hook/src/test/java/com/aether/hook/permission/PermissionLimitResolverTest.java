package com.aether.hook.permission;

import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
        assertEquals(1.75, PermissionLimitResolver.parseHighestDoublePrefixLimit(player, "aether.mult.", 1.0), 1e-9);

        PermissionLimitResolver resolver = new PermissionLimitResolver(null, 5_000L);
        assertEquals(1.75, resolver.resolveMaxDoubleLimit(player, "sell", null, "aether.mult.", Map.of(), 1.0), 1e-9);
        assertEquals(Double.POSITIVE_INFINITY,
                resolver.resolveMaxDoubleLimit(player, "unlim", null, "aether.limit.", Map.of(), 1.0, true));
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
