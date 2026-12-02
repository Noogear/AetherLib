package com.aether.packet;

import com.aether.hook.skin.SkinService;
import com.github.retrooper.packetevents.protocol.player.TextureProperty;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.UUID;

/**
 * PacketEvents profile adapter bridging {@link SkinService.ResolvedSkin} into PacketEvents
 * {@link TextureProperty} and {@link UserProfile} without coupling {@code aether-hook} to PacketEvents.
 */
public final class PacketSkinBridge {

    private PacketSkinBridge() {
    }

    public static TextureProperty toTextureProperty(SkinService.ResolvedSkin skin) {
        return new TextureProperty("textures", skin.value(), skin.signature());
    }

    public static UserProfile buildUserProfile(UUID entityUuid, @Nullable SkinService.ResolvedSkin skin) {
        List<TextureProperty> props = skin != null
                ? List.of(toTextureProperty(skin))
                : List.of();
        return new UserProfile(entityUuid, "", props);
    }
}
