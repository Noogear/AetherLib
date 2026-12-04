package com.aether.command.argument;

import com.aether.command.CommandContext;
import com.aether.command.spi.CommandMessages;
import com.aether.command.spi.DefaultCommandMessages;
import com.aether.text.TagArgs;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.argument.CustomArgumentType;
import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Strongly-typed argument adapter backed by Paper Brigadier native {@link ArgumentType}s or
 * client-compatible {@link CustomArgumentType.Converted} parsers with colored localized error
 * messages and rich Tooltip suggestions.
 */
public final class ArgumentTypeAdapter<T> {

    @FunctionalInterface
    public interface Parser<T> {
        Optional<T> parse(String raw);
    }

    @FunctionalInterface
    public interface Extractor<T> {
        T extract(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx, String name) throws CommandSyntaxException;
    }

    @FunctionalInterface
    public interface LocalizedErrorFactory {
        Component render(CommandMessages messages, Locale locale, String raw);
    }

    private final ArgumentType<?> brigadierType;
    private final @Nullable Function<Supplier<CommandMessages>, ArgumentType<?>> localizedType;
    private final Extractor<T> extractor;
    private final @Nullable SuggestionSource defaultSuggester;

    private ArgumentTypeAdapter(
            ArgumentType<?> brigadierType,
            Extractor<T> extractor,
            @Nullable SuggestionSource defaultSuggester,
            @Nullable Function<Supplier<CommandMessages>, ArgumentType<?>> localizedType
    ) {
        this.brigadierType = Objects.requireNonNull(brigadierType, "brigadierType");
        this.extractor = Objects.requireNonNull(extractor, "extractor");
        this.defaultSuggester = defaultSuggester;
        this.localizedType = localizedType;
    }

    ArgumentTypeAdapter<T> withMessages(Supplier<CommandMessages> messages) {
        return localizedType == null
                ? this
                : new ArgumentTypeAdapter<>(localizedType.apply(messages), extractor, defaultSuggester, localizedType);
    }

    public ArgumentType<?> brigadierType() {
        return brigadierType;
    }

    public T extract(com.mojang.brigadier.context.CommandContext<CommandSourceStack> ctx, String name) throws CommandSyntaxException {
        return extractor.extract(ctx, name);
    }

    public @Nullable SuggestionSource defaultSuggester() {
        return defaultSuggester;
    }

    public static <T> ArgumentTypeAdapter<T> nativeType(
            ArgumentType<?> brigadierType,
            Extractor<T> extractor,
            @Nullable SuggestionSource defaultSuggester
    ) {
        return new ArgumentTypeAdapter<>(brigadierType, extractor, defaultSuggester, null);
    }

    public static <T> ArgumentTypeAdapter<T> word(
            Class<T> targetClass,
            Parser<T> parser,
            @Nullable SuggestionSource suggester,
            @Nullable LocalizedErrorFactory errorFactory
    ) {
        return stringConverted(StringArgumentType.word(), targetClass, parser, suggester, errorFactory);
    }

    public static <T> ArgumentTypeAdapter<T> quoted(
            Class<T> targetClass,
            Parser<T> parser,
            @Nullable SuggestionSource suggester,
            @Nullable LocalizedErrorFactory errorFactory
    ) {
        return stringConverted(StringArgumentType.string(), targetClass, parser, suggester, errorFactory);
    }

    public static <T> ArgumentTypeAdapter<T> greedy(
            Class<T> targetClass,
            Parser<T> parser,
            @Nullable SuggestionSource suggester,
            @Nullable LocalizedErrorFactory errorFactory
    ) {
        return stringConverted(StringArgumentType.greedyString(), targetClass, parser, suggester, errorFactory);
    }

    private static <T> ArgumentTypeAdapter<T> stringConverted(
            StringArgumentType nativeType,
            Class<T> targetClass,
            Parser<T> parser,
            @Nullable SuggestionSource suggester,
            @Nullable LocalizedErrorFactory errorFactory
    ) {
        String typeName = targetClass.getSimpleName();
        Function<Supplier<CommandMessages>, ArgumentType<?>> factory =
                messagesSupplier -> new CustomArgumentType.Converted<T, String>() {
                    @Override
                    public T convert(String nativeValue) throws CommandSyntaxException {
                        return convert(nativeValue, null);
                    }

                    @Override
                    public <S> T convert(String nativeValue, S source) throws CommandSyntaxException {
                        Optional<T> resolved = parser.parse(nativeValue);
                        if (resolved.isPresent()) {
                            return resolved.get();
                        }
                        CommandMessages messages = messagesSupplier.get();
                        Locale locale = source instanceof CommandSourceStack stack
                                ? messages.resolveLocale(stack.getSender()) : Locale.US;
                        Component error = errorFactory != null
                                ? errorFactory.render(messages, locale, nativeValue)
                                : messages.render(locale, CommandMessages.KEY_INVALID_ARG,
                                        TagArgs.of("arg", typeName, "value", nativeValue));
                        throw new SimpleCommandExceptionType(Suggest.toBrigadierMessage(error)).create();
                    }

                    @Override
                    public ArgumentType<String> getNativeType() {
                        return nativeType;
                    }
                };
        return new ArgumentTypeAdapter<>(
                factory.apply(() -> DefaultCommandMessages.INSTANCE),
                (ctx, name) -> ctx.getArgument(name, targetClass),
                suggester,
                factory
        );
    }

    public static <T> WordBuilder<T> wordBuilder(Class<T> targetClass) {
        return new WordBuilder<>(targetClass);
    }

    public static final class WordBuilder<T> {
        private final Class<T> targetClass;
        private Parser<T> parser = s -> Optional.empty();
        private @Nullable SuggestionSource suggester;
        private @Nullable LocalizedErrorFactory errorFactory;

        private WordBuilder(Class<T> targetClass) {
            this.targetClass = targetClass;
        }

        public WordBuilder<T> parse(Function<String, @Nullable T> fn) {
            this.parser = raw -> Optional.ofNullable(fn.apply(raw));
            return this;
        }

        public WordBuilder<T> parseOptional(Parser<T> parser) {
            this.parser = parser;
            return this;
        }

        public WordBuilder<T> suggest(SuggestionSource source) {
            this.suggester = source;
            return this;
        }

        public WordBuilder<T> suggestItems(Function<CommandContext, List<Suggest.Item>> supplier) {
            this.suggester = SuggestionSource.sync(supplier);
            return this;
        }

        public WordBuilder<T> onInvalidLocalized(LocalizedErrorFactory errorFactory) {
            this.errorFactory = errorFactory;
            return this;
        }

        public WordBuilder<T> onInvalidKey(String key, String valuePlaceholder) {
            return onInvalidLocalized((messages, locale, raw) ->
                    messages.render(locale, key, TagArgs.of(valuePlaceholder, raw)));
        }

        public ArgumentTypeAdapter<T> build() {
            return word(targetClass, parser, suggester, errorFactory);
        }
    }
}
