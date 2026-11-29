package com.aether.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import org.bukkit.Bukkit;

/**
 * Version-aware DataWatcher metadata indices covering MC 1.21.4 through 26.3 cleanly
 * (including 1.21.9+ Avatar metadata index shifts).
 */
public final class MetadataSchemaRegistry {

    // Base Entity (0..7)
    public static final int ENTITY_FLAGS = 0;
    public static final byte FLAG_ON_FIRE = 0x01;
    public static final byte FLAG_CROUCHING = 0x02;
    public static final byte FLAG_INVISIBLE = 0x20;
    public static final byte FLAG_GLOWING = 0x40;

    public static final int ENTITY_CUSTOM_NAME = 2;
    public static final int ENTITY_CUSTOM_NAME_VISIBLE = 3;
    public static final int ENTITY_SILENT = 4;
    public static final int ENTITY_NO_GRAVITY = 5;
    public static final int ENTITY_POSE = 6;

    // ArmorStand (15..21)
    public static final int ARMOR_STAND_FLAGS = 15;
    public static final byte ARMOR_STAND_SMALL = 0x01;
    public static final byte ARMOR_STAND_ARMS = 0x04;
    public static final byte ARMOR_STAND_NO_BASE_PLATE = 0x08;
    public static final byte ARMOR_STAND_MARKER = 0x10;
    public static final int ARMOR_STAND_HEAD_ROT = 16;
    public static final int ARMOR_STAND_BODY_ROT = 17;
    public static final int ARMOR_STAND_LEFT_ARM_ROT = 18;
    public static final int ARMOR_STAND_RIGHT_ARM_ROT = 19;
    public static final int ARMOR_STAND_LEFT_LEG_ROT = 20;
    public static final int ARMOR_STAND_RIGHT_LEG_ROT = 21;

    // Display common (8..22)
    public static final int DISPLAY_INTERPOLATION_DELAY = 8;
    public static final int DISPLAY_TRANSFORM_INTERP_DURATION = 9;
    public static final int DISPLAY_TRANSLATION = 11;
    public static final int DISPLAY_SCALE = 12;
    public static final int DISPLAY_BILLBOARD = 15;
    public static final int DISPLAY_BRIGHTNESS = 16;
    public static final int DISPLAY_VIEW_RANGE = 17;
    public static final int DISPLAY_SHADOW_RADIUS = 18;
    public static final int DISPLAY_SHADOW_STRENGTH = 19;
    public static final int FULL_BRIGHT_OVERRIDE = (15 << 4) | (15 << 20);

    // TextDisplay (23..27)
    public static final int TEXT_DISPLAY_TEXT = 23;
    public static final int TEXT_DISPLAY_LINE_WIDTH = 24;
    public static final int TEXT_DISPLAY_BACKGROUND_COLOR = 25;
    public static final int TEXT_DISPLAY_OPACITY = 26;
    public static final int TEXT_DISPLAY_FLAGS = 27;
    public static final byte TEXT_SHADOW = 0x01;
    public static final byte TEXT_SEE_THROUGH = 0x02;
    public static final byte TEXT_DEFAULT_BACKGROUND = 0x04;
    public static final byte TEXT_ALIGN_LEFT = 0x08;
    public static final byte TEXT_ALIGN_RIGHT = 0x10;

    // ItemDisplay (23..24)
    public static final int ITEM_DISPLAY_STACK = 23;
    public static final int ITEM_DISPLAY_TRANSFORM = 24;

    // Interaction (8..10)
    public static final int INTERACTION_WIDTH = 8;
    public static final int INTERACTION_HEIGHT = 9;
    public static final int INTERACTION_RESPONSIVE = 10;

    private final ServerVersion serverVersion;

    public MetadataSchemaRegistry() {
        this(detectServerVersion());
    }

    public MetadataSchemaRegistry(ServerVersion serverVersion) {
        this.serverVersion = serverVersion;
    }

    public ServerVersion serverVersion() {
        return serverVersion;
    }

    /**
     * Player skin customization bitmask index:
     * 17 on MC 1.21.4..1.21.8, shifted to 16 on 1.21.9+..26.3 due to Avatar entity refactor.
     */
    public int playerSkinPartsIndex() {
        return serverVersion.isNewerThanOrEquals(ServerVersion.V_1_21_9) ? 16 : 17;
    }

    private static ServerVersion detectServerVersion() {
        try {
            if (PacketEvents.getAPI() != null && PacketEvents.getAPI().getServerManager() != null) {
                return PacketEvents.getAPI().getServerManager().getVersion();
            }
        } catch (Throwable ignored) {
        }
        try {
            if (Bukkit.getServer() != null) {
                String mc = Bukkit.getMinecraftVersion();
                if (mc != null && (mc.startsWith("26.") || mc.compareTo("1.21.9") >= 0)) {
                    return ServerVersion.V_1_21_9;
                }
            }
        } catch (Throwable ignored) {
        }
        return ServerVersion.V_1_21_4;
    }
}
