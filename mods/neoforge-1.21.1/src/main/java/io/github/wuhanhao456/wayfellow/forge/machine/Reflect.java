package io.github.wuhanhao456.wayfellow.forge.machine;

import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Small reflection helpers for optional mod adapters.
 *
 * <p>The bridge does not compile against AE2, Mekanism, Create or Immersive Engineering, so
 * a missing mod or a renamed member makes an adapter return empty and the next provider in
 * {@link MachineAccessRegistry} takes over. Methods are resolved on the named public API type
 * so calls into non-public implementation classes stay legal.
 */
public final class Reflect {
    private static final Map<String, Optional<Class<?>>> CLASSES = new ConcurrentHashMap<>();

    private Reflect() {
    }

    public static Optional<Class<?>> type(String name) {
        return CLASSES.computeIfAbsent(name, key -> {
            try {
                return Optional.of(Class.forName(key, false, Reflect.class.getClassLoader()));
            } catch (ClassNotFoundException | LinkageError ignored) {
                try {
                    return Optional.of(Class.forName(key, false, Thread.currentThread().getContextClassLoader()));
                } catch (ClassNotFoundException | LinkageError alsoIgnored) {
                    return Optional.empty();
                }
            }
        });
    }

    public static boolean isInstance(String typeName, @Nullable Object value) {
        return value != null && type(typeName).map(type -> type.isInstance(value)).orElse(false);
    }

    /** True when {@code value}'s class or one of its superclasses has the given simple name. */
    public static boolean hasClassNamed(@Nullable Object value, String simpleName) {
        for (Class<?> type = value == null ? null : value.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getSimpleName().equals(simpleName)) return true;
        }
        return false;
    }

    /** Invokes a public method declared on {@code owner} (an API interface or class). */
    public static @Nullable Object call(Class<?> owner, Object target, String name, Object... args) throws ReflectiveOperationException {
        Method method = find(owner, name, args);
        if (method == null) throw new NoSuchMethodException(owner.getName() + "#" + name + "/" + args.length);
        return method.invoke(target, args);
    }

    public static @Nullable Object callStatic(Class<?> owner, String name, Object... args) throws ReflectiveOperationException {
        Method method = find(owner, name, args);
        if (method == null || !Modifier.isStatic(method.getModifiers())) {
            throw new NoSuchMethodException(owner.getName() + "." + name + "/" + args.length);
        }
        return method.invoke(null, args);
    }

    /** Invokes a public no-argument method found anywhere on the target's public types, if present. */
    public static Optional<Object> callOptional(Object target, String name) {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            if (!Modifier.isPublic(type.getModifiers())) continue;
            try {
                Method method = type.getMethod(name);
                return Optional.ofNullable(method.invoke(target));
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    /** Reads a field declared on the target's class or a superclass, whatever its visibility. */
    public static Optional<Object> field(Object target, String name) {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return Optional.ofNullable(field.get(target));
            } catch (NoSuchFieldException ignored) {
                // Try the superclass.
            } catch (ReflectiveOperationException | RuntimeException failed) {
                return Optional.empty();
            }
        }
        return Optional.empty();
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static @Nullable Object enumConstant(String typeName, String constant) {
        return type(typeName)
            .filter(Class::isEnum)
            .map(type -> {
                try {
                    return (Object) Enum.valueOf((Class) type, constant);
                } catch (IllegalArgumentException ignored) {
                    return null;
                }
            })
            .orElse(null);
    }

    private static @Nullable Method find(Class<?> owner, String name, Object[] args) {
        for (Method method : owner.getMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != args.length) continue;
            Class<?>[] parameters = method.getParameterTypes();
            boolean applicable = true;
            for (int index = 0; index < args.length && applicable; index++) {
                applicable = args[index] == null
                    ? !parameters[index].isPrimitive()
                    : wrap(parameters[index]).isInstance(args[index]);
            }
            if (applicable) return method;
        }
        return null;
    }

    private static Class<?> wrap(Class<?> type) {
        if (!type.isPrimitive()) return type;
        if (type == int.class) return Integer.class;
        if (type == long.class) return Long.class;
        if (type == boolean.class) return Boolean.class;
        if (type == double.class) return Double.class;
        if (type == float.class) return Float.class;
        if (type == short.class) return Short.class;
        if (type == byte.class) return Byte.class;
        return Character.class;
    }
}
