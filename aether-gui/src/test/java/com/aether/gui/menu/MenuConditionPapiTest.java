package com.aether.gui.menu;

import com.aether.text.placeholder.ExternalPlaceholderBackend;
import com.aether.item.GuiItems;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MenuConditionPapiTest {

    @Test
    void menuConditionsEvaluateExternalPapiNumericStringAndTruthiness() {
        Player player = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> UUID.randomUUID();
                    case "getName" -> "Steve";
                    case "getPlayer" -> proxy;
                    case "isOnline" -> true;
                    default -> null;
                }
        );

        ExternalPlaceholderBackend backend = new ExternalPlaceholderBackend() {
            @Override
            public @Nullable String resolve(@Nullable OfflinePlayer target, String id, String params) {
                if ("vault".equals(id) && "eco_balance".equals(params)) return "2500.5";
                if ("player".equals(id) && "world".equals(params)) return "skyblock";
                if ("essentials".equals(id) && "godmode".equals(params)) return "false";
                if ("luckperms".equals(id) && "groups".equals(params)) return "default,vip,mvp";
                return null;
            }
        };

        try {
            GuiItems.setExternalPlaceholderBackend(null, backend);
            MenuCondition rich = MenuCondition.compile("%vault_eco_balance% >= 1000 && %player_world% == 'skyblock'", Map.of());
            assertTrue(rich.test(player, MenuSession.EMPTY));

            MenuCondition tooPoor = MenuCondition.compile("%vault_eco_balance% >= 5000", Map.of());
            assertFalse(tooPoor.test(player, MenuSession.EMPTY));

            MenuCondition groupCheck = MenuCondition.compile("%luckperms_groups% contains vip && !%essentials_godmode%", Map.of());
            assertTrue(groupCheck.test(player, MenuSession.EMPTY));

            MenuCondition inCheck = MenuCondition.compile("%player_world% in hub,skyblock,survival", Map.of());
            assertTrue(inCheck.test(player, MenuSession.EMPTY));
        } finally {
            GuiItems.setExternalPlaceholderBackend(null, null);
        }
    }
}
