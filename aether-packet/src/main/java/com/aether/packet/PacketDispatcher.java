package com.aether.packet;

import com.aether.loop.ShardedEventLoop;
import com.aether.loop.ShardedEventLoopGroup;
import com.aether.runtime.hub.AetherServiceHub;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBundle;
import io.netty.util.concurrent.FastThreadLocal;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.UUID;

/** Atomic packet bundles with pre-encoded shared buffers (per ClientVersion) and FastThreadLocal flush coalescing. */
public final class PacketDispatcher {

    public static PacketDispatcher sharedOrLocal(@Nullable Plugin owner) {
        return owner == null ? new PacketDispatcher()
                : AetherServiceHub.forPlugin(owner).engine(PacketDispatcher.class, _ -> new PacketDispatcher());
    }

    public static ShardedEventLoopGroup eventLoops(Plugin owner, int workers) {
        var hub = AetherServiceHub.forPlugin(owner);
        var dispatcher = sharedOrLocal(owner);
        var result = hub.engine(ShardedEventLoopGroup.class, host -> {
            int configured = host.getName().equals("AetherLib") && host instanceof JavaPlugin plugin
                    ? plugin.getConfig().getInt("event-loop-threads", 0) : workers;
            var loops = new ShardedEventLoopGroup(host.getName(), configured, dispatcher::flushCurrentThreadFrame,
                    error -> host.getSLF4JLogger().error("Aether event loop failure", error));
            loops.startAll();
            return loops;
        });
        dispatcher.loops = result;
        result.setFrameEndHook(dispatcher::flushCurrentThreadFrame);
        return result;
    }

    private volatile @Nullable ShardedEventLoopGroup loops;

    private final FastThreadLocal<FrameBuffer> threadFrame = new FastThreadLocal<>() {
        @Override protected FrameBuffer initialValue() { return new FrameBuffer(); }
    };
    private final ThreadLocal<FrameBuffer> manualFrame = new ThreadLocal<>();
    private final ThreadLocal<WrapperPlayServerBundle> bundleDelimiter =
            ThreadLocal.withInitial(WrapperPlayServerBundle::new);

    private WrapperPlayServerBundle bundleDelimiter() {
        return bundleDelimiter.get();
    }

    /** Flushes deferred Netty writes queued on the current {@link ShardedEventLoop} thread. */
    public int flushCurrentThreadFrame() {
        FrameBuffer buffer = threadFrame.getIfExists();
        return buffer != null ? buffer.flushAll() : 0;
    }

    /** Executes {@code work} with coalesced packet flushing and returns the number of flushed users. */
    public int runInFrame(Runnable work) {
        if (currentFrame() != null) {
            work.run();
            return 0;
        }
        FrameBuffer buffer = new FrameBuffer();
        manualFrame.set(buffer);
        int flushed;
        try {
            work.run();
        } finally {
            manualFrame.remove();
            flushed = buffer.flushAll();
        }
        return flushed;
    }

    private @Nullable FrameBuffer currentFrame() {
        var group = loops;
        if (group != null) {
            Thread current = Thread.currentThread();
            if (current instanceof ShardedEventLoop.ShardThread shardThread) {
                ShardedEventLoop owner = shardThread.owner();
                if (group.owns(owner)) {
                    return threadFrame.get();
                }
            }
        }
        return manualFrame.get();
    }

    private @Nullable ShardedEventLoop remoteShard(User user) {
        var group = loops;
        UUID id = user.getUUID();
        if (group == null || id == null) return null;
        var shard = group.spatialShard(id);
        return shard.inEventLoop() ? null : shard;
    }

    public void executeForViewer(User user, Runnable render) {
        var shard = loops == null ? null : remoteShard(user);
        if (shard == null) render.run();
        else shard.execute(render);
    }

    public void writeOrSend(@Nullable User user, @Nullable PacketWrapper<?> packet) {
        if (user == null || packet == null) return;
        var target = loops == null ? null : remoteShard(user);
        if (target != null) {
            target.execute(() -> writeOrSend(user, packet));
            return;
        }
        writeDirect(user, packet, currentFrame());
    }

    public void writeOrSendBatch(@Nullable User user, @Nullable List<PacketWrapper<?>> packets) {
        if (user == null || packets == null || packets.isEmpty()) return;
        var target = loops == null ? null : remoteShard(user);
        if (target != null) {
            var snapshot = List.copyOf(packets);
            target.execute(() -> writeOrSendBatch(user, snapshot));
            return;
        }
        FrameBuffer frame = currentFrame();
        for (int i = 0, size = packets.size(); i < size; i++) {
            user.writePacketSilently(packets.get(i));
        }
        if (frame != null) {
            frame.markDirty(user);
        } else {
            user.flushPackets();
        }
    }

    public void writeAtomicBundle(@Nullable User user, @Nullable List<PacketWrapper<?>> packets) {
        if (user == null || packets == null || packets.isEmpty()) return;
        var target = loops == null ? null : remoteShard(user);
        if (target != null) {
            var snapshot = List.copyOf(packets);
            target.execute(() -> writeAtomicBundle(user, snapshot));
            return;
        }
        FrameBuffer frame = currentFrame();
        boolean bundled = packets.size() > 1;
        WrapperPlayServerBundle delimiter = bundled ? bundleDelimiter() : null;
        if (bundled) user.writePacketSilently(delimiter);
        for (int i = 0, size = packets.size(); i < size; i++) {
            user.writePacketSilently(packets.get(i));
        }
        if (bundled) user.writePacketSilently(delimiter);
        if (frame != null) {
            frame.markDirty(user);
        } else {
            user.flushPackets();
        }
    }

    public void broadcastAtomicBundle(Collection<User> users, List<PacketWrapper<?>> packets) {
        if (users.isEmpty() || packets.isEmpty()) return;
        if (packets.size() == 1) {
            broadcastSharedPacket(users, packets.getFirst());
            return;
        }
        if (users.size() <= 2) {
            List<PacketWrapper<?>> snap = loops != null ? List.copyOf(packets) : packets;
            for (User user : users) {
                writeAtomicBundle(user, snap);
            }
            return;
        }
        dispatchPreEncoded(users, packets, true);
    }

    public void broadcastSharedPacket(Collection<User> users, @Nullable PacketWrapper<?> packet) {
        if (users.isEmpty() || packet == null) return;
        if (users.size() <= 2) {
            for (User user : users) {
                writeOrSend(user, packet);
            }
            return;
        }
        dispatchPreEncoded(users, List.of(packet), false);
    }

    public void broadcastSharedBatch(Collection<User> users, List<PacketWrapper<?>> packets) {
        if (users.isEmpty() || packets.isEmpty()) return;
        if (users.size() <= 2) {
            List<PacketWrapper<?>> snap = loops != null ? List.copyOf(packets) : packets;
            for (User user : users) {
                writeOrSendBatch(user, snap);
            }
            return;
        }
        dispatchPreEncoded(users, packets, false);
    }

    /** Encodes each packet ONCE per ClientVersion bucket BEFORE dispatching retained slices across shards. */
    private void dispatchPreEncoded(Collection<User> users, List<PacketWrapper<?>> packets, boolean bundled) {
        ClientVersion firstVersion = null;
        boolean mixedVersions = false;
        Object sampleChannel = null;
        for (User u : users) {
            if (u == null) continue;
            if (sampleChannel == null && u.getChannel() != null) {
                sampleChannel = u.getChannel();
            }
            ClientVersion v = u.getClientVersion();
            if (v != null) {
                if (firstVersion == null) firstVersion = v;
                else if (firstVersion != v) mixedVersions = true;
            }
        }
        if (sampleChannel == null || PacketEvents.getAPI() == null) {
            dispatchFallback(users, packets, bundled);
            return;
        }
        if (!mixedVersions) {
            encodeAndFanOut(users, sampleChannel, packets, bundled);
            return;
        }
        EnumMap<ClientVersion, List<User>> byVersion = new EnumMap<>(ClientVersion.class);
        List<User> noVersion = null;
        for (User u : users) {
            if (u == null) continue;
            ClientVersion v = u.getClientVersion();
            if (v == null) {
                if (noVersion == null) noVersion = new ArrayList<>();
                noVersion.add(u);
            } else {
                byVersion.computeIfAbsent(v, _ -> new ArrayList<>()).add(u);
            }
        }
        for (List<User> group : byVersion.values()) {
            Object ch = firstChannel(group);
            if (ch != null) encodeAndFanOut(group, ch, packets, bundled);
            else dispatchFallback(group, packets, bundled);
        }
        if (noVersion != null) {
            dispatchFallback(noVersion, packets, bundled);
        }
    }

    private void dispatchFallback(Collection<User> users, List<PacketWrapper<?>> packets, boolean bundled) {
        List<PacketWrapper<?>> snap = loops != null ? List.copyOf(packets) : packets;
        for (User u : users) {
            if (u == null) continue;
            if (bundled) {
                writeAtomicBundle(u, snap);
            } else {
                writeOrSendBatch(u, snap);
            }
        }
    }

    private static @Nullable Object firstChannel(List<User> users) {
        for (User u : users) {
            if (u.getChannel() != null) return u.getChannel();
        }
        return null;
    }

    private void encodeAndFanOut(
            Collection<User> users,
            Object sampleChannel,
            List<PacketWrapper<?>> packets,
            boolean bundled
    ) {
        var proto = PacketEvents.getAPI().getProtocolManager();
        int capacity = packets.size() + (bundled ? 2 : 0);
        List<Object> encoded = new ArrayList<>(capacity);
        try {
            if (bundled) {
                Object[] delimiterBufs = proto.transformWrappers(new WrapperPlayServerBundle(), sampleChannel, true);
                for (Object buf : delimiterBufs) {
                    if (buf != null) encoded.add(buf);
                }
            }
            for (int i = 0, n = packets.size(); i < n; i++) {
                PacketWrapper<?> pkt = packets.get(i);
                if (pkt == null) continue;
                Object[] bufs = proto.transformWrappers(pkt, sampleChannel, true);
                for (Object buf : bufs) {
                    if (buf != null) encoded.add(buf);
                }
            }
            if (bundled) {
                if (encoded.size() <= 1) return;
                Object first = encoded.getFirst();
                encoded.add(ByteBufHelper.retainedDuplicate(first));
            }
            if (encoded.isEmpty()) return;
            var group = loops;
            if (group == null) {
                writeBuffersOnCurrentThread(users, encoded);
                return;
            }
            IdentityHashMap<ShardedEventLoop, List<User>> remote = null;
            List<User> local = null;
            for (User u : users) {
                if (u == null || u.getChannel() == null) continue;
                UUID id = u.getUUID();
                ShardedEventLoop shard = id == null ? null : group.spatialShard(id);
                if (shard == null || shard.inEventLoop()) {
                    if (local == null) local = new ArrayList<>();
                    local.add(u);
                } else {
                    if (remote == null) remote = new IdentityHashMap<>();
                    remote.computeIfAbsent(shard, _ -> new ArrayList<>()).add(u);
                }
            }
            if (remote != null) {
                for (var entry : remote.entrySet()) {
                    ShardedEventLoop shard = entry.getKey();
                    List<User> targets = entry.getValue();
                    if (shard.isShutdown()) continue;
                    List<Object> shardRetained = retainCopies(encoded);
                    try {
                        shard.execute(() -> {
                            try {
                                writeBuffersOnCurrentThread(targets, shardRetained);
                            } finally {
                                releaseAll(shardRetained);
                            }
                        });
                    } catch (Throwable ex) {
                        releaseAll(shardRetained);
                        throw ex;
                    }
                }
            }
            if (local != null) {
                writeBuffersOnCurrentThread(local, encoded);
            }
        } finally {
            releaseAll(encoded);
        }
    }

    private static List<Object> retainCopies(List<Object> source) {
        List<Object> out = new ArrayList<>(source.size());
        try {
            for (int i = 0, n = source.size(); i < n; i++) {
                out.add(ByteBufHelper.retainedDuplicate(source.get(i)));
            }
            return out;
        } catch (Throwable ex) {
            releaseAll(out);
            throw ex;
        }
    }

    private static void releaseAll(List<Object> buffers) {
        for (int i = 0, n = buffers.size(); i < n; i++) {
            Object buf = buffers.get(i);
            if (buf != null && ByteBufHelper.refCnt(buf) > 0) {
                ByteBufHelper.release(buf);
            }
        }
    }

    private void writeBuffersOnCurrentThread(Collection<User> users, List<Object> encoded) {
        FrameBuffer frame = currentFrame();
        boolean ownManual = false;
        if (frame == null) {
            frame = new FrameBuffer();
            manualFrame.set(frame);
            ownManual = true;
        }
        try {
            for (User target : users) {
                if (target == null || target.getChannel() == null) continue;
                for (int i = 0, n = encoded.size(); i < n; i++) {
                    Object buf = encoded.get(i);
                    Object slice = ByteBufHelper.retainedDuplicate(buf);
                    try {
                        target.writePacketSilently(slice);
                    } catch (Throwable failure) {
                        if (ByteBufHelper.refCnt(slice) > 0) ByteBufHelper.release(slice);
                        throw failure;
                    }
                }
                frame.markDirty(target);
            }
        } finally {
            if (ownManual) {
                manualFrame.remove();
                frame.flushAll();
            }
        }
    }

    private void writeDirect(User user, PacketWrapper<?> packet, @Nullable FrameBuffer frame) {
        if (frame != null) {
            user.writePacketSilently(packet);
            frame.markDirty(user);
        } else {
            user.sendPacketSilently(packet);
        }
    }

    public static final class FrameBuffer {
        private final IdentityHashMap<User, Boolean> seen = new IdentityHashMap<>(64);
        private final ArrayList<User> dirtyUsers = new ArrayList<>(64);

        public void markDirty(User user) {
            if (user != null && seen.put(user, Boolean.TRUE) == null) {
                dirtyUsers.add(user);
            }
        }

        public int flushAll() {
            int count = dirtyUsers.size();
            if (count == 0) return 0;
            try {
                for (int i = 0; i < count; i++) {
                    dirtyUsers.get(i).flushPackets();
                }
            } finally {
                dirtyUsers.clear();
                seen.clear();
            }
            return count;
        }
    }
}
