package com.aether.packet;

import com.aether.loop.FrameFlusher;
import com.aether.loop.ShardedEventLoop;
import com.aether.loop.ShardedEventLoopGroup;
import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBundle;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.List;
import java.util.UUID;

/** Atomic packet bundles with shared encoded buffers and scoped flush coalescing. */
public final class PacketDispatcher implements FrameFlusher {

    public static PacketDispatcher sharedOrLocal(@Nullable Plugin owner) {
        return owner == null ? new PacketDispatcher()
                : AetherServiceHub.forPlugin(owner).engine(PacketDispatcher.class, host -> new PacketDispatcher());
    }

    public static ShardedEventLoopGroup eventLoops(Plugin owner, int workers) {
        var hub = AetherServiceHub.forPlugin(owner);
        var dispatcher = sharedOrLocal(owner);
        var result = hub.engine(ShardedEventLoopGroup.class, host -> {
            int configured = host.getName().equals("AetherLib") && host instanceof JavaPlugin plugin
                    ? plugin.getConfig().getInt("event-loop-threads", 0) : workers;
            var loops = new ShardedEventLoopGroup(host.getName(), configured, dispatcher,
                    error -> host.getSLF4JLogger().error("Aether event loop failure", error));
            loops.startAll();
            return loops;
        });
        dispatcher.loops = result;
        result.setFrameFlusher(dispatcher);
        return result;
    }

    private volatile ShardedEventLoopGroup loops;

    private static volatile @Nullable WrapperPlayServerBundle bundleDelimiter;

    private final ScopedValue<FrameBuffer> activeFrame = ScopedValue.newInstance();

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
    public int runInFrame(Object frameBuffer, Runnable work) {
        FrameBuffer buffer = (FrameBuffer) frameBuffer;
        if (activeFrame.isBound()) {
            work.run();
            return 0;
        }
        int flushed;
        try {
            ScopedValue.where(activeFrame, buffer).run(work);
        } finally {
            flushed = buffer.flushAll();
        }
        return flushed;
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

    private boolean repartition(Collection<User> users, Supplier<Consumer<Collection<User>>> prepare) {
        var group = loops;
        if (group == null) return false;
        IdentityHashMap<ShardedEventLoop, List<User>> byShard = null;
        for (User user : users) {
            if (user != null && user.getUUID() != null && !group.spatialShard(user.getUUID()).inEventLoop()) {
                byShard = new IdentityHashMap<>();
                break;
            }
        }
        if (byShard == null) return false;
        List<User> local = new ArrayList<>();
        for (User user : users) {
            if (user == null) continue;
            var shard = user.getUUID() == null ? null : group.spatialShard(user.getUUID());
            if (shard == null || shard.inEventLoop()) local.add(user);
            else byShard.computeIfAbsent(shard, ignored -> new ArrayList<>()).add(user);
        }
        var send = prepare.get();
        byShard.forEach((shard, targets) -> shard.execute(() -> send.accept(targets)));
        if (!local.isEmpty()) send.accept(local);
        return true;
    }

    public void writeOrSend(@Nullable User user, @Nullable PacketWrapper<?> packet) {
        if (user == null || packet == null) {
            return;
        }
        var target = loops == null ? null : remoteShard(user);
        if (target != null) {
            target.execute(() -> writeOrSend(user, packet));
            return;
        }
        FrameBuffer frame = activeFrame.isBound() ? activeFrame.get() : null;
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
        var target = loops == null ? null : remoteShard(user);
        if (target != null) {
            var snapshot = List.copyOf(packets);
            target.execute(() -> writeOrSendBatch(user, snapshot));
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
        var target = loops == null ? null : remoteShard(user);
        if (target != null) {
            var snapshot = List.copyOf(packets);
            target.execute(() -> writeAtomicBundle(user, snapshot));
            return;
        }
        if (packets.size() > 1) user.writePacket(bundleDelimiter());
        for (var packet : packets) {
            user.writePacket(packet);
        }
        if (packets.size() > 1) user.writePacket(bundleDelimiter());
        markDirtyOrFlush(user);
    }

    public void broadcastAtomicBundle(Collection<User> users, List<PacketWrapper<?>> packets) {
        if (users.isEmpty() || packets.isEmpty()) {
            return;
        }
        if (loops != null && repartition(users, () -> {
            var snapshot = List.copyOf(packets);
            return targets -> broadcastAtomicBundle(targets, snapshot);
        })) return;
        if (users.size() <= 2) {
            for (User user : users) {
                writeAtomicBundle(user, packets);
            }
            return;
        }

        if (packets.size() == 1) {
            broadcastSharedPacket(users, packets.getFirst());
            return;
        }
        var bundled = new ArrayList<PacketWrapper<?>>(packets.size() + 2);
        bundled.add(bundleDelimiter());
        bundled.addAll(packets);
        bundled.add(bundleDelimiter());
        broadcastSharedBatch(users, bundled);
    }

    public void broadcastSharedPacket(Collection<User> users, @Nullable PacketWrapper<?> packet) {
        if (users.isEmpty() || packet == null) {
            return;
        }
        if (loops != null && repartition(users, () -> targets -> broadcastSharedPacket(targets, packet))) return;
        if (users.size() <= 2) {
            for (User user : users) {
                writeOrSend(user, packet);
            }
            return;
        }

        fanOut(users, packet);
    }

    public void broadcastSharedBatch(Collection<User> users, List<PacketWrapper<?>> packets) {
        if (users.isEmpty() || packets.isEmpty()) {
            return;
        }
        if (loops != null && repartition(users, () -> {
            var snapshot = List.copyOf(packets);
            return targets -> broadcastSharedBatch(targets, snapshot);
        })) return;
        if (users.size() <= 2) {
            for (User user : users) {
                writeOrSendBatch(user, packets);
            }
            return;
        }

        Runnable write = () -> {
            for (var packet : packets) {
                fanOut(users, packet);
            }
        };
        if (activeFrame.isBound()) {
            write.run();
        } else {
            runInFrame(createFrameBuffer(), write);
        }
    }

    private void fanOut(Collection<User> users, PacketWrapper<?> packet) {
        FrameBuffer frame = activeFrame.isBound() ? activeFrame.get() : null;
        Object channel = null;
        for (User user : users) {
            if (user != null && user.getChannel() != null) {
                channel = user.getChannel();
                break;
            }
        }
        if (channel == null) {
            for (User user : users) {
                if (user != null) writeDirect(user, packet, frame);
            }
            return;
        }

        Object[] buffers = PacketEvents.getAPI().getProtocolManager().transformWrappers(packet, channel, true);
        try {
            for (Object buffer : buffers) {
                if (buffer == null) continue;
                for (User target : users) {
                    if (target == null || target.getChannel() == null) continue;
                    Object slice = ByteBufHelper.retainedDuplicate(buffer);
                    try {
                        target.writePacketSilently(slice);
                    } catch (Throwable failure) {
                        if (ByteBufHelper.refCnt(slice) > 0) {
                            ByteBufHelper.release(slice);
                        }
                        throw failure;
                    }
                    if (frame != null) frame.markDirty(target);
                }
            }
        } finally {
            for (Object buffer : buffers) {
                if (buffer != null && ByteBufHelper.refCnt(buffer) > 0) ByteBufHelper.release(buffer);
            }
            if (frame == null) {
                for (User target : users) {
                    if (target != null && target.getChannel() != null) target.flushPackets();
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
        FrameBuffer buffer = activeFrame.isBound() ? activeFrame.get() : null;
        if (buffer != null) {
            buffer.markDirty(user);
        } else {
            user.flushPackets();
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
            if (count == 0) {
                return 0;
            }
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
