package com.aether.runtime.tag;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Hierarchical dot-separated semantic tag (e.g. {@code state.marked.frostbite}).
 *
 * <p>Matching follows prefix semantics: {@code state.marked.frostbite} matches
 * {@code state.marked} and {@code state}. At runtime, {@link TagIndex} expands all
 * ancestor segments into {@code long[]} bitmasks for single-instruction matching.
 */
public final class HierarchicalTag implements Comparable<HierarchicalTag> {

    private final String value;
    private final List<String> hierarchy;

    private HierarchicalTag(String normalized, List<String> hierarchy) {
        this.value = normalized;
        this.hierarchy = hierarchy;
    }

    public static HierarchicalTag of(String raw) {
        Objects.requireNonNull(raw, "tag");
        String normalized = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        int len = normalized.length();
        if (len == 0) {
            throw new IllegalArgumentException("HierarchicalTag must not be blank");
        }
        List<String> chain = new ArrayList<>(4);
        int segStart = 0;
        for (int i = 0; i <= len; i++) {
            boolean end = (i == len);
            char ch = end ? '.' : normalized.charAt(i);
            if (ch == '.') {
                if (i == segStart) {
                    throw new IllegalArgumentException("Empty segment in HierarchicalTag: " + raw);
                }
                chain.add(end ? normalized : normalized.substring(0, i));
                segStart = i + 1;
            } else if (!((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_')) {
                throw new IllegalArgumentException("Illegal char '" + ch + "' in HierarchicalTag: " + raw);
            }
        }
        return new HierarchicalTag(normalized, List.copyOf(chain));
    }

    public String value() {
        return value;
    }

    /** Returns every tag in the ancestor chain from root to self (inclusive). */
    public List<String> hierarchy() {
        return hierarchy;
    }

    /** Returns {@code true} if {@code this} tag is equal to or more specific than {@code query}. */
    public boolean matches(HierarchicalTag query) {
        String q = query.value;
        if (value.equals(q)) {
            return true;
        }
        return value.length() > q.length()
                && value.startsWith(q)
                && value.charAt(q.length()) == '.';
    }

    public int depth() {
        return hierarchy.size();
    }

    @Override
    public int compareTo(HierarchicalTag other) {
        return this.value.compareTo(other.value);
    }

    @Override
    public boolean equals(Object obj) {
        return this == obj || (obj instanceof HierarchicalTag other && value.equals(other.value));
    }

    @Override
    public int hashCode() {
        return value.hashCode();
    }

    @Override
    public String toString() {
        return value;
    }
}
