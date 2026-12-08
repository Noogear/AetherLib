package com.aether.text;

import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.ExternalPlaceholderBackend;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Load-time compiled MiniMessage template eliminating per-call {@code <noprefix>} scanning,
 * {@code {key}} normalization, static prefix re-parsing, and static message deserialization.
 */
public final class CompiledMessage {

    public static final CompiledMessage EMPTY = new CompiledMessage("", "", false, false, true, false,
            CompiledPlaceholderTemplate.EMPTY, Component.empty(), null);

    private final String raw;
    private final String normalizedBody;
    private final boolean suppressPrefix;
    private final boolean explicitPrefixTag;
    private final boolean purePlain;
    private final boolean hasDynamicPlaceholders;
    private final CompiledPlaceholderTemplate compiledPlaceholders;
    private final @Nullable Component staticBody;
    private final @Nullable Locale bakedLocale;
    private volatile @Nullable PrefixCache prefixCache;

    private record PrefixCache(Component prefixKey, Component combined) {}

    private CompiledMessage(
            String raw,
            String normalizedBody,
            boolean suppressPrefix,
            boolean explicitPrefixTag,
            boolean purePlain,
            boolean hasDynamicPlaceholders,
            CompiledPlaceholderTemplate compiledPlaceholders,
            @Nullable Component staticBody,
            @Nullable Locale bakedLocale
    ) {
        this.raw = raw;
        this.normalizedBody = normalizedBody;
        this.suppressPrefix = suppressPrefix;
        this.explicitPrefixTag = explicitPrefixTag;
        this.purePlain = purePlain;
        this.hasDynamicPlaceholders = hasDynamicPlaceholders;
        this.compiledPlaceholders = compiledPlaceholders;
        this.staticBody = staticBody;
        this.bakedLocale = bakedLocale;
    }

    public static CompiledMessage compile(@Nullable String raw) {
        return compile(raw, null);
    }

    public static CompiledMessage compile(@Nullable String raw, @Nullable Locale locale) {
        if (raw == null || raw.isEmpty()) {
            return EMPTY;
        }
        boolean suppressPrefix = raw.contains("<noprefix>");
        String body = suppressPrefix ? raw.replace("<noprefix>", "") : raw;
        if (body.isEmpty()) {
            return new CompiledMessage(raw, "", true, false, true, false,
                    CompiledPlaceholderTemplate.EMPTY, Component.empty(), locale);
        }
        boolean explicitPrefix = body.contains("<prefix>") || body.contains("{prefix}");
        String normalized = AetherText.normalizePlaceholders(body, null);
        boolean purePlain = AetherText.isPurePlainNoBraces(body);
        CompiledPlaceholderTemplate ext = CompiledPlaceholderTemplate.compile(normalized);
        boolean hasExt = !ext.isStatic();
        boolean hasDynamic = explicitPrefix || hasExt || containsBracePlaceholder(body);

        Component prebuilt = null;
        if (purePlain) {
            prebuilt = Component.text(body);
        } else if (!hasDynamic) {
            // Static MiniMessage markup (no {var}, no <prefix>, no PAPI) -> bake once!
            prebuilt = AetherText.miniMessage(locale).deserialize(normalized);
        }
        return new CompiledMessage(raw, normalized, suppressPrefix, explicitPrefix, purePlain, hasDynamic, ext, prebuilt, locale);
    }

    public String raw() {
        return raw;
    }

    public String normalizedBody() {
        return normalizedBody;
    }

    public boolean isEmpty() {
        return normalizedBody.isEmpty();
    }

    public boolean suppressPrefix() {
        return suppressPrefix;
    }

    public boolean hasExplicitPrefixTag() {
        return explicitPrefixTag;
    }

    public boolean isPurePlain() {
        return purePlain;
    }

    public boolean hasExternalPlaceholders() {
        return !compiledPlaceholders.isStatic();
    }

    public CompiledPlaceholderTemplate compiledPlaceholders() {
        return compiledPlaceholders;
    }

    public Component render() {
        return render((Locale) null, TagResolver.empty());
    }

    public Component render(TagResolver... resolvers) {
        return render((Locale) null, resolvers);
    }

    public Component render(@Nullable Locale locale, TagResolver... resolvers) {
        return renderInternal(locale, null, null, null, null, TagArgs.combine(resolvers));
    }

    public Component renderNoItalic(@Nullable Locale locale, TagResolver... resolvers) {
        return render(locale, resolvers).decorationIfAbsent(TextDecoration.ITALIC, TextDecoration.State.FALSE);
    }

    /**
     * Renders this template with a pre-compiled static {@code prefixComponent} without re-parsing
     * the prefix markup on every delivery.
     */
    public Component renderWithPrefix(
            @Nullable Locale locale,
            @Nullable Component prefixComponent,
            @Nullable ExternalPlaceholderBackend backend,
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            TagResolver... resolvers
    ) {
        return renderInternal(locale, prefixComponent, backend, owner, viewer, TagArgs.combine(resolvers));
    }

    public Component renderWithPrefix(
            @Nullable Locale locale,
            @Nullable Component prefixComponent,
            @Nullable ExternalPlaceholderBackend backend,
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            TagResolver combinedResolver
    ) {
        return renderInternal(locale, prefixComponent, backend, owner, viewer,
                combinedResolver != null ? combinedResolver : TagResolver.empty());
    }

    private Component renderInternal(
            @Nullable Locale locale,
            @Nullable Component prefixComponent,
            @Nullable ExternalPlaceholderBackend backend,
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer,
            TagResolver extra
    ) {
        if (normalizedBody.isEmpty()) {
            return Component.empty();
        }
        boolean applyPrefix = !suppressPrefix && prefixComponent != null && !prefixComponent.equals(Component.empty());
        boolean hasExtra = extra != null && extra != TagResolver.empty();

        // Fast path 1: pure plain text or fully pre-baked static component with no extra dynamic tags
        if (staticBody != null && !hasExtra && localeCompatible(locale)) {
            if (!applyPrefix) {
                return staticBody;
            }
            PrefixCache cached = this.prefixCache;
            if (cached != null && cached.prefixKey() == prefixComponent) {
                return cached.combined();
            }
            Component combined = Component.empty().append(prefixComponent).append(staticBody);
            this.prefixCache = new PrefixCache(prefixComponent, combined);
            return combined;
        }

        TagResolver effectiveResolver = extra;
        if (explicitPrefixTag && applyPrefix) {
            TagResolver prefixRes = Placeholder.component("prefix", prefixComponent);
            effectiveResolver = hasExtra ? TagResolver.resolver(prefixRes, extra) : prefixRes;
        }

        MiniMessage mm = AetherText.miniMessage(locale != null ? locale : bakedLocale);
        ExternalPlaceholderBackend effBackend = backend != null ? backend : AetherText.externalPlaceholderBackend();

        Component bodyComp;
        if (hasExternalPlaceholders() && effBackend != null && effBackend.isAvailable()) {
            bodyComp = compiledPlaceholders.renderComponent(effBackend, owner, viewer, mm, effectiveResolver);
        } else {
            bodyComp = effectiveResolver == TagResolver.empty()
                    ? mm.deserialize(normalizedBody)
                    : mm.deserialize(normalizedBody, effectiveResolver);
        }

        if (applyPrefix && !explicitPrefixTag) {
            return Component.empty().append(prefixComponent).append(bodyComp);
        }
        return bodyComp;
    }

    private boolean localeCompatible(@Nullable Locale requested) {
        if (purePlain || requested == null) {
            return true;
        }
        if (bakedLocale == null) {
            return normalizedBody.indexOf(':') < 0;
        }
        return requested.getLanguage().equalsIgnoreCase(bakedLocale.getLanguage());
    }

    private static boolean containsBracePlaceholder(String s) {
        int open = s.indexOf('{');
        return open >= 0 && s.indexOf('}', open + 1) > open + 1;
    }

    @Override
    public boolean equals(Object o) {
        return this == o || (o instanceof CompiledMessage other && raw.equals(other.raw));
    }

    @Override
    public int hashCode() {
        return raw.hashCode();
    }

    @Override
    public String toString() {
        return "CompiledMessage[raw=" + raw + ']';
    }
}
