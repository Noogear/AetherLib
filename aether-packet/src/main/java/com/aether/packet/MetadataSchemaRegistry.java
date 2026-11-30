package com.aether.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;

/**
 * Version-aware DataWatcher metadata index schema for Minecraft 1.21.4+ entities.
 * Eliminates EntityLib while handling protocol index shifts cleanly (e.g., 1.21.9 Avatar split).
 */
public final class MetadataSchemaRegistry {

    public static final int FULL_BRIGHT_OVERRIDE = (15 << 4) | (15 << 20);
    public static final int ITEM_DISPLAY_TRANSFORM = 24;

    // Base Entity (0..7)
    public static final int ENTITY_FLAGS = 0;
    public static final byte FLAG_ON_FIRE = 0x01;
    public static final byte FLAG_CROUCHING = 0x02;
    public static final byte FLAG_SPRINTING = 0x08;
    public static final byte FLAG_SWIMMING = 0x10;
    public static final byte FLAG_INVISIBLE = 0x20;
    public static final byte FLAG_GLOWING = 0x40;
    public static final byte FLAG_ELYTRA = (byte) 0x80;

    public static final int ENTITY_AIR_TICKS = 1;
    public static final int ENTITY_CUSTOM_NAME = 2;
    public static final int ENTITY_CUSTOM_NAME_VISIBLE = 3;
    public static final int ENTITY_SILENT = 4;
    public static final int ENTITY_NO_GRAVITY = 5;
    public static final int ENTITY_POSE = 6;
    public static final int ENTITY_TICKS_FROZEN = 7;

    // LivingEntity (8..14)
    public static final int LIVING_HAND_STATES = 8;
    public static final int LIVING_HEALTH = 9;

    // Mob (15)
    public static final int MOB_FLAGS = 15;
    public static final byte MOB_FLAG_NO_AI = 0x01;
    public static final byte MOB_FLAG_LEFT_HANDED = 0x02;
    public static final byte MOB_FLAG_AGGRESSIVE = 0x04;

    // AgeableMob (16) and Piglin (17, index 16 is IMMUNE_TO_ZOMBIFICATION)
    public static final int AGEABLE_IS_BABY = 16;
    public static final int PIGLIN_IS_BABY = 17;

    // TameableAnimal (17..18)
    public static final int TAMEABLE_FLAGS = 17;
    public static final byte TAMEABLE_SITTING = 0x01;
    public static final byte TAMEABLE_TAMED = 0x04;
    public static final int TAMEABLE_OWNER = 18;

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

    // AbstractDisplay (8..22)
    public static final int DISPLAY_INTERPOLATION_DELAY = 8;
    public static final int DISPLAY_TRANSFORM_INTERP_DURATION = 9;
    public static final int DISPLAY_POS_ROT_INTERP_DURATION = 10;
    public static final int DISPLAY_TRANSLATION = 11;
    public static final int DISPLAY_SCALE = 12;
    public static final int DISPLAY_LEFT_ROTATION = 13;
    public static final int DISPLAY_RIGHT_ROTATION = 14;
    public static final int DISPLAY_BILLBOARD = 15;
    public static final int DISPLAY_BRIGHTNESS = 16;
    public static final int DISPLAY_VIEW_RANGE = 17;
    public static final int DISPLAY_SHADOW_RADIUS = 18;
    public static final int DISPLAY_SHADOW_STRENGTH = 19;
    public static final int DISPLAY_WIDTH = 20;
    public static final int DISPLAY_HEIGHT = 21;
    public static final int DISPLAY_GLOW_COLOR = 22;

    // TextDisplay (23..27)
    public static final int TEXT_DISPLAY_TEXT = 23;
    public static final int TEXT_DISPLAY_LINE_WIDTH = 24;
    public static final int TEXT_DISPLAY_BACKGROUND_COLOR = 25;
    public static final int TEXT_DISPLAY_OPACITY = 26;
    public static final int TEXT_DISPLAY_FLAGS = 27;
    public static final byte TEXT_SHADOW = 0x01;
    public static final byte TEXT_SEE_THROUGH = 0x02;
    public static final byte TEXT_DEFAULT_BACKGROUND = 0x04;

    // ItemDisplay / BlockDisplay
    public static final int ITEM_DISPLAY_ITEM = 23;
    public static final int ITEM_DISPLAY_STACK = 23;
    public static final byte TEXT_ALIGN_LEFT = 0x08;
    public static final int ITEM_DISPLAY_TYPE = 24;
    public static final int BLOCK_DISPLAY_STATE = 23;

    // Interaction (8..10)
    public static final int INTERACTION_WIDTH = 8;
    public static final int INTERACTION_HEIGHT = 9;
    public static final int INTERACTION_RESPONSIVE = 10;

    // Species-specific indices (MC 1.21.4+)
    public static final int SLIME_SIZE = 16;
    public static final int ALLAY_DANCING = 16;
    public static final int ARMADILLO_STATE = 17;
    public static final int SNIFFER_STATE = 17;
    public static final int CREEPER_STATE = 16;
    public static final int CREEPER_CHARGED = 17;

    public static final int FOX_VARIANT = 17;
    public static final int FOX_FLAGS = 18;
    public static final byte FOX_SITTING = 0x01;
    public static final byte FOX_CROUCHING = 0x04;
    public static final byte FOX_INTERESTED = 0x08;
    public static final byte FOX_POUNCING = 0x10;
    public static final byte FOX_SLEEPING = 0x20;

    public static final int BEE_FLAGS = 17;
    public static final byte BEE_ANGRY = 0x02;
    public static final byte BEE_HAS_STUNG = 0x04;
    public static final byte BEE_HAS_NECTAR = 0x08;
    public static final int BEE_ANGER_TICKS = 18;

    public static final int WOLF_BEGGING = 19;
    public static final int WOLF_COLLAR = 20;
    public static final int WOLF_ANGER_TIME = 21;

    public static final int CAT_VARIANT = 19;
    public static final int CAT_LYING = 20;
    public static final int CAT_RELAXED = 21;

    // Extended species metadata indices (LibsDisguises / MC 1.21.4+ FlagWatcher mappings)
    public static final int PANDA_SNEEZE_COUNTER = 18;
    public static final int PANDA_EAT_COUNTER = 19;
    public static final int PANDA_FLAGS = 22;
    public static final byte PANDA_SNEEZE = 0x02;
    public static final byte PANDA_ROLLING = 0x04;
    public static final byte PANDA_SITTING = 0x08;
    public static final byte PANDA_ON_BACK = 0x10;

    public static final int AXOLOTL_PLAYING_DEAD = 18;
    public static final int PUFFERFISH_STATE = 17;
    public static final int SHULKER_PEEK = 17;
    public static final int ENDERMAN_SCREAMING = 17;
    public static final int ENDERMAN_STARED_AT = 18;
    public static final int SPELLCASTER_SPELL = 17;
    public static final int BLAZE_FLAGS = 16;
    public static final byte BLAZE_ON_FIRE = 0x01;
    public static final int GHAST_CHARGING = 16;
    public static final int VEX_FLAGS = 16;
    public static final byte VEX_CHARGING = 0x01;
    public static final int PIGLIN_DANCING = 19;
    public static final int BAT_FLAGS = 16;
    public static final byte BAT_RESTING = 0x01;
    public static final int POLAR_BEAR_STANDING = 17;
    public static final int STRIDER_SHAKING = 18;
    public static final int CREAKING_IS_ACTIVE = 17;

    // Entity status event IDs
    public static final int STATUS_IRON_GOLEM_ATTACK = 4;
    public static final int STATUS_RAVAGER_ATTACK = 4;
    public static final int STATUS_WOLF_SHAKE = 8;
    public static final int STATUS_SHEEP_EAT = 10;
    public static final int STATUS_IRON_GOLEM_OFFER_FLOWER = 11;
    public static final int STATUS_SQUID_INK = 19;
    public static final int STATUS_FOX_CHEW = 45;
    public static final int STATUS_WARDEN_TENDRIL = 61;
    public static final int STATUS_WARDEN_SONIC = 62;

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
     * Checks whether the target entity type exists in the running server's protocol version
     * (e.g. preventing 1.21.9/1.21.11 entities from spawning on a 1.21.4 server).
     */
    public boolean isEntitySupported(EntityType type) {
        if (type == null) {
            return false;
        }
        return type.getId(serverVersion.toClientVersion()) >= 0;
    }

    /**
     * Checks whether the sound asset exists in the running server's protocol version.
     */
    public boolean isSoundSupported(com.github.retrooper.packetevents.protocol.sound.Sound sound) {
        if (sound == null) {
            return false;
        }
        return sound.getId(serverVersion.toClientVersion()) >= 0;
    }

    /**
     * Player skin customization bitmask index:
     * 17 on MC 1.21.4..1.21.8, shifted to 16 on 1.21.9+ due to the Avatar superclass refactor.
     */
    public int playerSkinPartsIndex() {
        return serverVersion.isNewerThanOrEquals(ServerVersion.V_1_21_9) ? 16 : 17;
    }

    /**
     * Player main hand index:
     * 18 on MC 1.21.4..1.21.8, shifted to 15 on 1.21.9+.
     */
    public int playerMainHandIndex() {
        return serverVersion.isNewerThanOrEquals(ServerVersion.V_1_21_9) ? 15 : 18;
    }

    public static boolean isTameable(EntityType type) {
        return type.equals(EntityTypes.WOLF)
            || type.equals(EntityTypes.CAT)
            || type.equals(EntityTypes.PARROT);
    }

    public static boolean isSlimeLike(EntityType type) {
        return type.equals(EntityTypes.SLIME) || type.equals(EntityTypes.MAGMA_CUBE);
    }

    private static ServerVersion detectServerVersion() {
        try {
            if (PacketEvents.getAPI() != null && PacketEvents.getAPI().getServerManager() != null) {
                return PacketEvents.getAPI().getServerManager().getVersion();
            }
        } catch (Throwable ignored) {
            // Unit tests without a running PacketEvents platform fall back cleanly.
        }
        return ServerVersion.V_1_21_4;
    }
}
