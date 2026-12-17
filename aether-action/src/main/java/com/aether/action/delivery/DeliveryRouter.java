package com.aether.action.delivery;

import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.Supplier;

public final class DeliveryRouter {
    private static final RewardDeliveryChannel DEFAULT_CLAIM_BOX = (_, _) -> DeliveryResult.DEFERRED_CLAIM_BOX;
    private static final Map<String, BiFunction<Boolean, Map<String, RewardDeliveryChannel>, String>> MODE_RESOLVERS = Map.of(
            "auto", (_, _) -> "direct",
            "claim", (_, _) -> "direct",
            "mail", (manual, ch) -> manual && !ch.containsKey("mail") ? "direct" : "mail"
    );
    private final ConcurrentHashMap<String, RewardDeliveryChannel> channels = new ConcurrentHashMap<>();

    public DeliveryRouter() {
        this(new DirectDeliveryChannel());
    }

    DeliveryRouter(RewardDeliveryChannel direct) {
        channels.put("direct", Objects.requireNonNull(direct, "direct"));
        channels.put("claim_box", DEFAULT_CLAIM_BOX);
    }

    private static void validateChannelId(String id) {
        if (id == null || !id.matches("[a-z][a-z0-9_]{0,15}")) {
            throw new IllegalArgumentException("Invalid delivery channel: " + id);
        }
    }

    public void register(String id, RewardDeliveryChannel channel) {
        validateChannelId(id);
        Objects.requireNonNull(channel, "channel");
        if (channels.putIfAbsent(id, channel) != null) {
            throw new IllegalStateException("Delivery channel already registered: " + id);
        }
    }

    public void replace(String id, RewardDeliveryChannel channel) {
        validateChannelId(id);
        Objects.requireNonNull(channel, "channel");
        channels.put(id, channel);
    }

    public AutoCloseable register(@Nullable Plugin owner, String id, RewardDeliveryChannel channel) {
        validateChannelId(id);
        Objects.requireNonNull(channel, "channel");
        if (channels.putIfAbsent(id, channel) != null) {
            throw new IllegalStateException("Delivery channel already registered: " + id);
        }
        if (owner == null) {
            return () -> channels.remove(id, channel);
        }
        var hub = AetherServiceHub.forPlugin(owner);
        class Registration implements AutoCloseable {
            @Override
            public void close() {
                channels.remove(id, channel);
                hub.forget(owner, this);
            }
        }
        var registration = new Registration();
        try {
            return hub.track(owner, registration);
        } catch (RuntimeException error) {
            registration.close();
            throw error;
        }
    }

    public AutoCloseable replace(@Nullable Plugin owner, String id, RewardDeliveryChannel channel) {
        validateChannelId(id);
        Objects.requireNonNull(channel, "channel");
        RewardDeliveryChannel previous = channels.put(id, channel);
        Runnable restore = () -> {
            if (previous != null) {
                channels.replace(id, channel, previous);
            } else {
                channels.remove(id, channel);
            }
        };
        if (owner == null) {
            return restore::run;
        }
        var hub = AetherServiceHub.forPlugin(owner);
        class Registration implements AutoCloseable {
            @Override
            public void close() {
                restore.run();
                hub.forget(owner, this);
            }
        }
        var registration = new Registration();
        try {
            return hub.track(owner, registration);
        } catch (RuntimeException error) {
            registration.close();
            throw error;
        }
    }

    public @Nullable RewardDeliveryChannel channel(String id) {
        return id == null ? null : channels.get(id);
    }

    public DeliveryResult route(String mode, String overflow, boolean manual, DeliveryRequest request,
                                Supplier<Boolean> reserve) {
        return route(mode, overflow, manual, request, _ -> reserve.get());
    }

    public DeliveryResult route(String mode, String overflow, boolean manual, DeliveryRequest request,
                                Predicate<String> reserve) {
        if ("claim".equals(mode) && !manual) {
            return DeliveryResult.DEFERRED_CLAIM_BOX;
        }
        var resolver = MODE_RESOLVERS.get(mode);
        if (resolver == null) {
            throw new IllegalArgumentException("Invalid claim mode: " + mode);
        }
        String id = resolver.apply(manual, channels);
        var channel = channels.getOrDefault(id, DEFAULT_CLAIM_BOX);
        var result = channel.deliver(request, () -> reserve.test(id));
        if (result != DeliveryResult.OVERFLOW) return result;
        String fallbackId = (overflow == null || overflow.isBlank()) ? "claim_box" : overflow;
        var fallback = channels.getOrDefault(fallbackId, DEFAULT_CLAIM_BOX);
        return fallback == channel
                ? DeliveryResult.DEFERRED_CLAIM_BOX
                : fallback.deliver(request, () -> reserve.test(fallbackId));
    }
}
