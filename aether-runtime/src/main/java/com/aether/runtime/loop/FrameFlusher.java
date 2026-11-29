package com.aether.runtime.loop;

/**
 * Optional per-frame flush hook invoked around every {@link ShardedEventLoop} simulation tick
 * (implemented by {@code aether-packet}'s {@code PacketDispatcher} to coalesce Netty flushes
 * without coupling {@code aether-runtime} to PacketEvents).
 */
public interface FrameFlusher {

    FrameFlusher NOOP = new FrameFlusher() {
        @Override
        public Object createFrameBuffer() {
            return new Object();
        }

        @Override
        public void beginFrame(Object frameBuffer) {
        }

        @Override
        public int endFrame() {
            return 0;
        }
    };

    Object createFrameBuffer();

    void beginFrame(Object frameBuffer);

    int endFrame();
}
