package com.aether.loop;

/**
 * Optional per-frame flush hook invoked around every {@link ShardedEventLoop} simulation tick
 * (implemented by {@code aether-packet}'s {@code PacketDispatcher} to coalesce Netty flushes
 * without coupling {@code aether-loop} to PacketEvents).
 */
public interface FrameFlusher {

    FrameFlusher NOOP = new FrameFlusher() {
        @Override
        public Object createFrameBuffer() {
            return new Object();
        }

        @Override
        public int runInFrame(Object frameBuffer, Runnable work) {
            work.run();
            return 0;
        }
    };

    Object createFrameBuffer();

    int runInFrame(Object frameBuffer, Runnable work);
}
