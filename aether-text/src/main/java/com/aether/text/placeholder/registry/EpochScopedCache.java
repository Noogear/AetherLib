package com.aether.text.placeholder.registry;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

final class EpochScopedCache {
    private static final Duration EPOCH_LIFETIME = Duration.ofMinutes(1);
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicLong global = new AtomicLong();
    private final Cache<Object, Long> subjects = Caffeine.newBuilder().maximumSize(262_144).expireAfterAccess(EPOCH_LIFETIME).build();
    private final Cache<Key, Value> values = Caffeine.newBuilder().maximumSize(262_144)
            .expireAfter(Expiry.writing((Key key, Value value) -> Duration.ofNanos(value.ttlNanos()))).build();
    private final LongAdder hits = new LongAdder();
    private final LongAdder misses = new LongAdder();
    private volatile boolean hasTaggedInvalidations;

    void retainEpochsFor(long ttlNanos) {
        var expiration = subjects.policy().expireAfterAccess().orElseThrow();
        long needed = ttlNanos > Long.MAX_VALUE / 2 ? Long.MAX_VALUE : ttlNanos * 2;
        if (needed > expiration.getExpiresAfter(java.util.concurrent.TimeUnit.NANOSECONDS)) {
            expiration.setExpiresAfter(needed, java.util.concurrent.TimeUnit.NANOSECONDS);
        }
    }

    void invalidateAll() {
        global.incrementAndGet();
    }

    void invalidate(Object subject) {
        if (subject instanceof Tagged) {
            hasTaggedInvalidations = true;
        }
        subjects.put(subject, sequence.incrementAndGet());
    }

    private long epoch(@Nullable Object subject) {
        if (subject == null) {
            return 0L;
        }
        Long stamp = subjects.getIfPresent(subject);
        return stamp == null ? 0L : stamp;
    }

    @Nullable String resolve(int slot, @Nullable String args, long ttlNanos, TagEpoch tag,
                             @Nullable Object first, @Nullable Object second, @Nullable Group group, Supplier<String> resolver) {
        Key key = new Key(slot, args, first, second, group);
        long globalStamp = global.get();
        long tagStamp = tag.version.get();
        long firstStamp = 0L;
        long secondStamp = 0L;
        long firstTagStamp = 0L;
        long secondTagStamp = 0L;
        long groupStamp = 0L;
        long groupTagStamp = 0L;
        if (!subjects.asMap().isEmpty()) {
            firstStamp = epoch(first);
            secondStamp = epoch(second);
            groupStamp = epoch(group);
            if (hasTaggedInvalidations) {
                firstTagStamp = epoch(first == null ? null : new Tagged(tag, first));
                secondTagStamp = epoch(second == null ? null : new Tagged(tag, second));
                groupTagStamp = epoch(group == null ? null : new Tagged(tag, group));
            }
        }
        Value cached = values.getIfPresent(key);
        if (cached != null && cached.global() == globalStamp && cached.tag() == tagStamp
                && cached.first() == firstStamp && cached.second() == secondStamp
                && cached.firstTag() == firstTagStamp && cached.secondTag() == secondTagStamp
                && cached.group() == groupStamp && cached.groupTag() == groupTagStamp) {
            hits.increment();
            return cached.text();
        }
        misses.increment();
        String text = resolver.get();
        if (text != null) {
            values.put(key, new Value(text, ttlNanos, globalStamp, tagStamp, firstStamp, secondStamp,
                    firstTagStamp, secondTagStamp, groupStamp, groupTagStamp));
        }
        return text;
    }

    void clear() {
        hasTaggedInvalidations = false;
        invalidateAll();
        values.invalidateAll();
        subjects.invalidateAll();
    }

    long hits() { return hits.sum(); }
    long misses() { return misses.sum(); }
    long epochs() { return subjects.estimatedSize(); }

    static final class TagEpoch {
        final AtomicLong version = new AtomicLong();
    }

    record Tagged(TagEpoch tag, Object subject) { }
    record Group(Object id) { }

    private record Key(int slot, @Nullable String args, @Nullable Object first, @Nullable Object second, @Nullable Group group) { }

    private record Value(String text, long ttlNanos, long global, long tag, long first, long second,
                         long firstTag, long secondTag, long group, long groupTag) { }
}
