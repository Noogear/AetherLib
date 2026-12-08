package com.aether.config.bind;

import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Default;
import com.aether.config.annotation.Key;
import com.aether.config.annotation.NonBlank;
import com.aether.config.annotation.PostLoad;
import com.aether.config.annotation.Range;
import com.aether.config.annotation.RequiresRestart;
import com.aether.config.annotation.Version;
import com.aether.config.diagnostic.ConfigDiagnostics;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;

/**
 * Cached reflection metadata for Java {@code record} config schemas.
 * Uses {@link ClassValue} so unloaded addon classloaders can be garbage-collected cleanly.
 */
public final class PropertySchema {

    public record PostLoadHook(String name, MethodHandle handle, int paramKind, @Nullable Class<?> paramType) {
        static final int NO_ARG = 0;
        static final int DIAGNOSTICS = 1;
        static final int CONTEXT = 2;
    }

    private static final ClassValue<List<PropertySchema>> SCHEMA_CACHE = new ClassValue<>() {
        @Override
        protected List<PropertySchema> computeValue(Class<?> type) {
            return introspect(type);
        }
    };

    private static final ClassValue<MethodHandle> RECORD_CTOR_CACHE = new ClassValue<>() {
        @Override
        protected MethodHandle computeValue(Class<?> recordClass) {
            RecordComponent[] components = recordClass.getRecordComponents();
            Class<?>[] paramTypes = new Class<?>[components.length];
            for (int i = 0; i < components.length; i++) {
                paramTypes[i] = components[i].getType();
            }
            try {
                Constructor<?> ctor = recordClass.getDeclaredConstructor(paramTypes);
                ctor.setAccessible(true);
                MethodHandle mh = MethodHandles.privateLookupIn(recordClass, MethodHandles.lookup())
                        .unreflectConstructor(ctor);
                return mh.asType(mh.type().changeReturnType(Object.class))
                        .asSpreader(Object[].class, paramTypes.length);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Missing canonical constructor on record " + recordClass.getName(), e);
            }
        }
    };

    private static final ClassValue<MethodHandle> NO_ARG_CTOR_CACHE = new ClassValue<>() {
        @Override
        protected MethodHandle computeValue(Class<?> cls) {
            try {
                Constructor<?> ctor = cls.getDeclaredConstructor();
                ctor.setAccessible(true);
                MethodHandle mh = MethodHandles.privateLookupIn(cls, MethodHandles.lookup()).unreflectConstructor(ctor);
                return mh.asType(mh.type().changeReturnType(Object.class));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Missing no-arg constructor on " + cls.getName(), e);
            }
        }
    };

    private static final ClassValue<List<PostLoadHook>> POST_LOAD_CACHE = new ClassValue<>() {
        @Override
        protected List<PostLoadHook> computeValue(Class<?> type) {
            List<PostLoadHook> hooks = null;
            MethodHandles.Lookup lookup = null;
            for (Method method : type.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(PostLoad.class)) {
                    continue;
                }
                int params = method.getParameterCount();
                if (params > 1) {
                    continue;
                }
                try {
                    method.setAccessible(true);
                    if (lookup == null) {
                        lookup = MethodHandles.privateLookupIn(type, MethodHandles.lookup());
                    }
                    MethodHandle mh = lookup.unreflect(method);
                    if (hooks == null) {
                        hooks = new ArrayList<>(2);
                    }
                    if (params == 0) {
                        hooks.add(new PostLoadHook(method.getName(), mh, PostLoadHook.NO_ARG, null));
                    } else {
                        Class<?> pType = method.getParameterTypes()[0];
                        int kind = pType == ConfigDiagnostics.class ? PostLoadHook.DIAGNOSTICS : PostLoadHook.CONTEXT;
                        hooks.add(new PostLoadHook(method.getName(), mh, kind, pType));
                    }
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException("Failed to unreflect @PostLoad on " + type.getName(), e);
                }
            }
            return hooks == null ? List.of() : List.copyOf(hooks);
        }
    };

    private final String javaName;
    private final Class<?> rawType;
    private final Type genericType;
    private final @Nullable Key keyAnnotation;
    private final @Nullable Default defaultAnnotation;
    private final @Nullable Comment commentAnnotation;
    private final @Nullable Range rangeAnnotation;
    private final @Nullable NonBlank nonBlankAnnotation;
    private final @Nullable Version versionAnnotation;
    private final @Nullable RequiresRestart requiresRestartAnnotation;
    private final MethodHandle getter;
    private final @Nullable MethodHandle setter;

    private PropertySchema(String javaName, Class<?> rawType, Type genericType, AnnotatedElement el,
                           MethodHandle getter, @Nullable MethodHandle setter) {
        this.javaName = javaName;
        this.rawType = rawType;
        this.genericType = genericType;
        this.keyAnnotation = el.getAnnotation(Key.class);
        this.defaultAnnotation = el.getAnnotation(Default.class);
        this.commentAnnotation = el.getAnnotation(Comment.class);
        this.rangeAnnotation = el.getAnnotation(Range.class);
        this.nonBlankAnnotation = el.getAnnotation(NonBlank.class);
        this.versionAnnotation = el.getAnnotation(Version.class);
        this.requiresRestartAnnotation = el.getAnnotation(RequiresRestart.class);
        this.getter = getter;
        this.setter = setter;
    }

    public static List<PropertySchema> forType(Class<?> type) {
        return SCHEMA_CACHE.get(type);
    }

    @SuppressWarnings("unchecked")
    public static <T> T instantiateRecord(Class<T> recordClass, Object[] args) {
        try {
            return (T) RECORD_CTOR_CACHE.get(recordClass).invokeExact(args);
        } catch (Throwable t) {
            throw new IllegalStateException("Failed to instantiate record " + recordClass.getName(), t);
        }
    }

    @SuppressWarnings("unchecked")
    public static <T> T instantiateNoArg(Class<T> type) {
        try {
            return (T) NO_ARG_CTOR_CACHE.get(type).invokeExact();
        } catch (Throwable t) {
            throw new IllegalStateException("Failed to instantiate " + type.getName(), t);
        }
    }

    public static List<PostLoadHook> postLoadHooks(Class<?> type) {
        return POST_LOAD_CACHE.get(type);
    }

    private static List<PropertySchema> introspect(Class<?> type) {
        if (type.isRecord()) {
            RecordComponent[] components = type.getRecordComponents();
            List<PropertySchema> schemas = new ArrayList<>(components.length);
            try {
                MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(type, MethodHandles.lookup());
                for (RecordComponent rc : components) {
                    schemas.add(new PropertySchema(rc.getName(), rc.getType(), rc.getGenericType(), rc,
                            lookup.unreflect(rc.getAccessor()), null));
                }
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Failed to introspect record " + type.getName(), e);
            }
            return List.copyOf(schemas);
        }
        List<PropertySchema> schemas = new ArrayList<>();
        try {
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(c, MethodHandles.lookup());
                int insertAt = 0;
                for (Field f : c.getDeclaredFields()) {
                    int m = f.getModifiers();
                    if (Modifier.isStatic(m) || Modifier.isTransient(m) || Modifier.isFinal(m) || f.isSynthetic()) continue;
                    f.setAccessible(true);
                    schemas.add(insertAt++, new PropertySchema(f.getName(), f.getType(), f.getGenericType(), f,
                            lookup.unreflectGetter(f), lookup.unreflectSetter(f)));
                }
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Failed to introspect fields on " + type.getName(), e);
        }
        return List.copyOf(schemas);
    }

    public String resolveKey(NamingStrategy naming) {
        if (keyAnnotation != null && !keyAnnotation.value().isEmpty()) {
            return keyAnnotation.value();
        }
        if (versionAnnotation != null && !versionAnnotation.key().isEmpty()) {
            return versionAnnotation.key();
        }
        return naming.format(javaName);
    }

    public String javaName() { return javaName; }
    public Class<?> rawType() { return rawType; }
    public Type genericType() { return genericType; }
    public @Nullable Default defaultValue() { return defaultAnnotation; }
    public @Nullable Comment comment() { return commentAnnotation; }
    public @Nullable Range range() { return rangeAnnotation; }
    public @Nullable NonBlank nonBlank() { return nonBlankAnnotation; }
    public @Nullable Version version() { return versionAnnotation; }
    public @Nullable RequiresRestart requiresRestart() { return requiresRestartAnnotation; }

    public @Nullable Object get(Object instance) {
        try {
            return getter.invoke(instance);
        } catch (Throwable t) {
            throw new IllegalStateException("Failed to read property '" + javaName + "'", t);
        }
    }

    public void set(Object instance, @Nullable Object value) {
        try {
            if (setter == null) throw new IllegalStateException("No setter for property " + javaName);
            setter.invoke(instance, value);
        } catch (Throwable t) {
            throw new IllegalStateException("Failed to write property '" + javaName + "'", t);
        }
    }
}
