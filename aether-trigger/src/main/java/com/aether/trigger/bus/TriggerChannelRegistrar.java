package com.aether.trigger.bus;

import com.aether.trigger.meta.TriggerType;
import org.bukkit.event.Event;

import java.util.function.Function;

public interface TriggerChannelRegistrar {
    AutoCloseable declare(String id);

    AutoCloseable register(TriggerType type);

    <E extends Event> AutoCloseable register(TriggerType type, Class<E> eventType,
                                             EventAdapter<E> adapter, FactExtractor<? super E> extractor);

    <E extends Event> AutoCloseable register(String id, Class<E> eventType,
                                             EventAdapter<E> adapter, FactExtractor<? super E> extractor);

    <E extends Event> AutoCloseable attach(String id, Class<E> eventType,
                                           EventAdapter<E> adapter, FactExtractor<? super E> extractor);

    <E extends Event> AutoCloseable register(String id, Class<E> eventType,
                                             Function<? super E, TriggerSignal> capture);
}
