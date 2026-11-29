package com.aether.packet;

import com.aether.runtime.loop.FrameFlusher;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBundle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;

/**
 * Pure PacketEvents dispatcher supporting atomic MC 1.19.4+ bundle delimiters (keeping
 * {@code PlayerInfoUpdate} outside bundles), frame-end flush coalescing (plugging directly into
 * {@code ShardedEventLoop} via {@link FrameFlusher}), and version-bucketed zero-copy
 * {@code retainedDuplicate()} ByteBuf fan-out for multi-viewer broadcasts.
 */
public final class PacketDispatcher implements FrameFlusher {

    private static volatile @Nullable WrapperPlayServerBundle bundleDelimiter;

    private final ThreadLocal<FrameBuffer> activeFrame = new ThreadLocal<>();

    private static WrapperPlayServerBundle bundleDelimiter() {
        WrapperPlayServerBundle cached = bundleDelimiter;
        if (cached == null) {
            cached = new WrapperPlayServerBundle();
            bundleDelimiter = cached;
        }
        return cached;
    }

    @Override
    public FrameBuffer createFrameBuffer() {
        return new FrameBuffer();
    }

    @Override
    public void beginFrame(Object frameBuffer) {
        if (frameBuffer instanceof FrameBuffer fb) {
            beginFrame(fb);
        }
    }

    public void beginFrame(FrameBuffer buffer) {
        activeFrame.set(buffer);
    }

    @Override
    public int endFrame() {
        FrameBuffer buffer = activeFrame.get();
        activeFrame.remove();
        return buffer != null ? buffer.flushAll() : 0;
    }

    public void writeOrSend(@Nullable User user, @Nullable PacketWrapper<?> packet) {
        if (user == null || packet == null) {
            return;
        }
        FrameBuffer frame = activeFrame.get();
        if (frame != null) {
            user.writePacket(packet);
            frame.markDirty(user);
        } else {
            user.sendPacket(packet);
        }
    }

    public void writeOrSendBatch(@Nullable User user, @Nullable List<PacketWrapper<?>> packets) {
        if (user == null || packets == null || packets.isEmpty()) {
            return;
        }
        for (int i = 0, size = packets.size(); i < size; i++) {
            user.writePacket(packets.get(i));
        }
        markDirtyOrFlush(user);
    }

    public void writeAtomicBundle(@Nullable User user, @Nullable List<PacketWrapper<?>> packets) {
        if (user == null || packets == null || packets.isEmpty()) {
            return;
        }
        int bundleStart = 0;
        while (bundleStart < packets.size() && packets.get(bundleStart) instanceof WrapperPlayServerPlayerInfoUpdate) {
            user.writePacket(packets.get(bundleStart));
            bundleStart++;
        }

        int bundledCount = packets.size() - bundleStart;
        if (bundledCount > 1 && supportsBundle(user)) {
            WrapperPlayServerBundle delim = bundleDelimiter();
            user.writePacket(delim);
            for (int i = bundleStart; i < packets.size(); i++) {
                user.writePacket(packets.get(i));
            }
            user.writePacket(delim);
        } else {
            for (int i = bundleStart; i < packets.size(); i++) {
                user.writePacket(packets.get(i));
            }
        }
        markDirtyOrFlush(user);
    }

    public void broadcastAtomicBundle(Collection<User> users, List<PacketWrapper<?>> packets) {
        if (users.isEmpty() || packets.isEmpty()) {
            return;
        }
        if (users.size() <= 2) {
            for (User user : users) {
                writeAtomicBundle(user, packets);
            }
            return;
        }

        int bundleStart = 0;
        while (bundleStart < packets.size() && packets.get(bundleStart) instanceof WrapperPlayServerPlayerInfoUpdate) {
            broadcastSharedPacket(users, packets.get(bundleStart));
            bundleStart++;
        }

        int bundledCount = packets.size() - bundleStart;
        if (bundledCount == 0) {
            return;
        }
        if (bundledCount == 1) {
            broadcastSharedPacket(users, packets.get(bundleStart));
            return;
        }

        WrapperPlayServerBundle delim = bundleDelimiter();
        for (User user : users) {
            if (user != null && supportsBundle(user)) {
                user.writePacket(delim);
            }
        }
        broadcastSharedBatch(users, packets.subList(bundleStart, packets.size()));
        for (User user : users) {
            if (user != null && supportsBundle(user)) {
                user.writePacket(delim);
                markDirtyOrFlush(user);
            }
        }
    }

    public void broadcastSharedPacket(Collection<User> users, @Nullable PacketWrapper<?> packet) {
        if (users.isEmpty() || packet == null) {
            return;
        }
        if (users.size() <= 2) {
            for (User user : users) {
                writeOrSend(user, packet);
            }
            return;
        }

        FrameBuffer frame = activeFrame.get();
        FrameBuffer buckets = frame != null ? frame : new FrameBuffer();
        buckets.bucketUsers(users);
        try {
            List<ClientVersion> usedVersions = buckets.usedVersions;
            for (int v = 0, vSize = usedVersions.size(); v < vSize; v++) {
                ArrayList<User> bucket = buckets.versionBuckets.get(usedVersions.get(v));
                fanOutBucket(bucket, packet, frame);
            }
        } finally {
            buckets.clearBuckets();
        }
    }

    public void broadcastSharedBatch(Collection<User> users, List<PacketWrapper<?>> packets) {
        if (users.isEmpty() || packets.isEmpty()) {
            return;
        }
        if (users.size() <= 2) {
            for (User user : users) {
                writeOrSendBatch(user, packets);
            }
            return;
        }

        FrameBuffer frame = activeFrame.get();
        FrameBuffer buckets = frame != null ? frame : new FrameBuffer();
        buckets.bucketUsers(users);
        try {
            List<ClientVersion> usedVersions = buckets.usedVersions;
            for (int p = 0, pSize = packets.size(); p < pSize; p++) {
                PacketWrapper<?> packet = packets.get(p);
                for (int v = 0, vSize = usedVersions.size(); v < vSize; v++) {
                    ArrayList<User> bucket = buckets.versionBuckets.get(usedVersions.get(v));
                    fanOutBucket(bucket, packet, frame);
                }
            }
        } finally {
            buckets.clearBuckets();
        }
    }

    private void fanOutBucket(ArrayList<User> bucket, PacketWrapper<?> packet, @Nullable FrameBuffer frame) {
        int size = bucket.size();
        if (size == 0) {
            return;
        }
        User rep = bucket.get(0);
        Object repChannel = rep.getChannel();
        if (size == 1 || repChannel == null) {
            for (int i = 0; i < size; i++) {
                writeDirect(bucket.get(i), packet, frame);
            }
            return;
        }

        Object[] rawBuffers = PacketEvents.getAPI().getProtocolManager().transformWrappers(packet, repChannel, true);
        try {
            for (Object rawBuf : rawBuffers) {
                if (rawBuf == null) {
                    continue;
                }
                for (int i = 0; i < size; i++) {
                    User target = bucket.get(i);
                    Object slice = ByteBufHelper.retainedDuplicate(rawBuf);
                    try {
                        target.writePacketSilently(slice);
                    } catch (Throwable t) {
                        ByteBufHelper.release(slice);
                        throw t;
                    }
                    if (frame != null) {
                        frame.markDirty(target);
                    }
                }
            }
        } finally {
            for (Object rawBuf : rawBuffers) {
                if (rawBuf != null && ByteBufHelper.refCnt(rawBuf) > 0) {
                    ByteBufHelper.release(rawBuf);
                }
            }
            packet.setBuffer(null);
            if (frame == null) {
                for (int i = 0; i < size; i++) {
                    bucket.get(i).flushPackets();
                }
            }
        }
    }

    private void writeDirect(User user, PacketWrapper<?> packet, @Nullable FrameBuffer frame) {
        if (frame != null) {
            user.writePacket(packet);
            frame.markDirty(user);
        } else {
            user.sendPacket(packet);
        }
    }

    private void markDirtyOrFlush(User user) {
        FrameBuffer buffer = activeFrame.get();
        if (buffer != null) {
            buffer.markDirty(user);
        } else {
            user.flushPackets();
        }
    }

    public static boolean supportsBundle(User user) {
        ClientVersion ver = user.getPacketVersion();
        return ver != null && ver.isNewerThanOrEquals(ClientVersion.V_1_19_4);
    }

    public static final class FrameBuffer {

        private final IdentityHashMap<User, Boolean> seen = new IdentityHashMap<>(64);
        private final ArrayList<User> dirtyUsers = new ArrayList<>(64);
        final EnumMap<ClientVersion, ArrayList<User>> versionBuckets = new EnumMap<>(ClientVersion.class);
        final ArrayList<ClientVersion> usedVersions = new ArrayList<>(4);

        public void markDirty(User user) {
            if (user != null && seen.put(user, Boolean.TRUE) == null) {
                dirtyUsers.add(user);
            }
        }

        void bucketUsers(Collection<User> users) {
            clearBuckets();
            for (User user : users) {
                if (user == null) {
                    continue;
                }
                ClientVersion version = user.getPacketVersion();
                if (version == null) {
                    version = ClientVersion.V_1_21_4;
                }
                ArrayList<User> list = versionBuckets.get(version);
                if (list == null) {
                    list = new ArrayList<>(users.size());
                    versionBuckets.put(version, list);
                }
                if (list.isEmpty()) {
                    usedVersions.add(version);
                }
                list.add(user);
            }
        }

        void clearBuckets() {
            for (int i = 0, size = usedVersions.size(); i < size; i++) {
                versionBuckets.get(usedVersions.get(i)).clear();
            }
            usedVersions.clear();
        }

        public int flushAll() {
            int count = dirtyUsers.size();
            if (count == 0) {
                return 0;
            }
            for (int i = 0; i < count; i++) {
                dirtyUsers.get(i).flushPackets();
            }
            dirtyUsers.clear();
            seen.clear();
            return count;
        }
    }
}
