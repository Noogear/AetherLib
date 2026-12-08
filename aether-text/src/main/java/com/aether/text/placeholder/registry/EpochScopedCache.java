package com.aether.text.placeholder.registry;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

final class EpochScopedCache {
    private static final int MAX_SUBJECTS = 65_536;
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicLong global = new AtomicLong();
    private final ConcurrentHashMap<Object, SubjectEpoch> subjects = new ConcurrentHashMap<>();
    private final Cache<Key, Value> values = Caffeine.newBuilder().maximumSize(262_144)
            .expireAfter(Expiry.writing((Key key, Value value) -> Duration.ofNanos(value.ttlNanos()))).build();
    private final LongAdder hits = new LongAdder();
    private final LongAdder misses = new LongAdder();
    private volatile boolean hasTaggedInvalidations;

    void retainEpochsFor(long ttlNanos) {
        // CHM epochs stay alive until clear() or bounded overflow eviction (bumps global stamp).
    }

    void invalidateAll() {
        global.incrementAndGet();
    }

    void invalidate(Object subject) {
        long stamp = sequence.incrementAndGet();
        if (subject instanceof Tagged tagged) {
            hasTaggedInvalidations = true;
            subjectEpoch(tagged.subject()).setTag(tagged.tag(), stamp);
        } else {
            subjectEpoch(subject).stamp = stamp;
        }
    }

    private SubjectEpoch subjectEpoch(Object subject) {
        SubjectEpoch existing = subjects.get(subject);
        if (existing != null) return existing;
        if (subjects.size() >= MAX_SUBJECTS) {
            global.incrementAndGet();
            subjects.clear();
            hasTaggedInvalidations = false;
        }
        return subjects.computeIfAbsent(subject, _ -> new SubjectEpoch());
    }

    @Nullable String resolve(int slot, @Nullable String args, long ttlNanos, TagEpoch tag,
                             @Nullable Object first, @Nullable Object second, @Nullable Group group, Supplier<String> resolver) {
        Key key = new Key(slot, args, first, second, group);
        long globalStamp = global.get();
        long tagStamp = tag.version.get();
        long firstStamp = 0L, secondStamp = 0L, firstTagStamp = 0L, secondTagStamp = 0L, groupStamp = 0L, groupTagStamp = 0L;
        if (!subjects.isEmpty()) {
            boolean tagged = hasTaggedInvalidations;
            SubjectEpoch fe = first != null ? subjects.get(first) : null;
            if (fe != null) { firstStamp = fe.stamp; if (tagged) firstTagStamp = fe.tagStamp(tag); }
            SubjectEpoch se = second != null ? subjects.get(second) : null;
            if (se != null) { secondStamp = se.stamp; if (tagged) secondTagStamp = se.tagStamp(tag); }
            SubjectEpoch ge = group != null ? subjects.get(group) : null;
            if (ge != null) { groupStamp = ge.stamp; if (tagged) groupTagStamp = ge.tagStamp(tag); }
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
        subjects.clear();
    }

    long hits() { return hits.sum(); }
    long misses() { return misses.sum(); }
    long epochs() { return subjects.size(); }

    private static final class SubjectEpoch {
        volatile long stamp;
        private volatile @Nullable ConcurrentHashMap<TagEpoch, Long> tagged;

        void setTag(TagEpoch tag, long value) {
            ConcurrentHashMap<TagEpoch, Long> map = tagged;
            if (map == null) {
                synchronized (this) {
                    map = tagged;
                    if (map == null) tagged = map = new ConcurrentHashMap<>(4);
                }
            }
            map.put(tag, value);
        }

        long tagStamp(TagEpoch tag) {
            ConcurrentHashMap<TagEpoch, Long> map = tagged;
            if (map == null) return 0L;
            Long v = map.get(tag);
            return v != null ? v : 0L;
        }
    }

    static final class TagEpoch {
        final AtomicLong version = new AtomicLong();
    }

    record Tagged(TagEpoch tag, Object subject) { }
    record Group(Object id) { }

    private record Key(int slot, @Nullable String args, @Nullable Object first, @Nullable Object second, @Nullable Group group) { }

    private record Value(String text, long ttlNanos, long global, long tag, long first, long second,
                         long firstTag, long secondTag, long group, long groupTag) { }
}
