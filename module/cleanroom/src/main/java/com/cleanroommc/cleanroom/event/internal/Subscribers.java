/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.event.internal;

import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.event.Event;
import com.cleanroommc.cleanroom.event.Event.Cancellable;
import com.cleanroommc.cleanroom.event.Event.Subscribe;
import com.cleanroommc.cleanroom.strata.event.EventRules;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.Sneaky;
import com.cleanroommc.vectra.api.multimap.objs.Obj2ObjMultimap;

import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.eventhandler.IGenericEvent;

import java.lang.invoke.LambdaConversionException;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Turns {@link Subscribe} methods into entries.
 */
public final class Subscribers {

    private static final MethodType CONSUMER = MethodType.methodType(void.class, Object.class);
    private static final MethodType PREDICATE = MethodType.methodType(boolean.class, Object.class);
    private static final Comparator<java.lang.reflect.Method> BY_SIGNATURE = Comparator
            .comparing(java.lang.reflect.Method::getName)
            .thenComparing(method -> MethodType.methodType(method.getReturnType(), method.getParameterTypes())
                    .toMethodDescriptorString());

    private Subscribers() { }

    public static Class<?> typeOf(Object target) {
        return target instanceof Class<?> type ? type : target.getClass();
    }

    /**
     * @param target an instance for its instance methods, including inherited ones, or a class for its static methods
     * @throws IllegalArgumentException if a method is malformed or {@code lookup} cannot reach it
     */
    public static List<Method> scan(Space space, MethodHandles.Lookup lookup, Object target, ModContainer owner) {
        boolean isStatic = target instanceof Class<?>;
        Class<?> type = typeOf(target);
        var out = new ArrayList<Method>();
        // Declaring classes of the non-private methods met so far, by signature, from the target up
        Obj2ObjMultimap<String, Class<?>> seen = Obj2ObjMultimap.list();
        for (Class<?> declaring = type; declaring != null; declaring = isStatic ? null : declaring.getSuperclass()) {
            for (java.lang.reflect.Method method : declaredMethods(declaring)) {
                Subscribe subscribe = method.getDeclaredAnnotation(Subscribe.class);
                if (subscribe == null || method.isSynthetic() || Modifier.isStatic(method.getModifiers()) != isStatic) {
                    continue;
                }
                if (!Modifier.isPrivate(method.getModifiers()) && overridden(seen, method)) {
                    continue;
                }
                out.add(method(space, lookup, isStatic ? null : target, method, subscribe, owner));
            }
        }
        return out;
    }

    // A private helper that mentions an absent optional dependency fails getDeclaredMethods
    // Listing the public methods then keeps the listeners Forge's own scan would still find
    // Sorted, since reflection order isn't stable across launches and events.json ordinals count in this order
    public static java.lang.reflect.Method[] declaredMethods(Class<?> type) {
        java.lang.reflect.Method[] methods;
        try {
            methods = type.getDeclaredMethods();
        } catch (NoClassDefFoundError missingType) {
            CleanroomLog.events()
                    .debug("{} declares a method whose types cannot be resolved ({}), registering its public "
                                    + "methods only",
                            type.getName(), missingType.getMessage());
            methods = Arrays.stream(type.getMethods())
                    .filter(method -> method.getDeclaringClass() == type)
                    .toArray(java.lang.reflect.Method[]::new);
        }
        Arrays.sort(methods, BY_SIGNATURE);
        return methods;
    }

    /**
     * The entries of {@code target}'s static methods, as {@link #scan} makes them, without reading its methods.
     *
     * @param lookup full privilege access to {@code target}
     */
    public static List<Method> indexed(Space space, MethodHandles.Lookup lookup, Class<?> target, List<Indexed> methods,
            ModContainer owner) {
        var out = new ArrayList<Method>(methods.size());
        for (Indexed method : methods) {
            ClassInfo.Annotation subscribe = method.annotation();
            out.add(method(space, null, target, method.name(), method.handle().type(), method.generic(), subscribe.get(
                            "priority", Event.Priority.NORMAL),
                    subscribe.get("receiveCanceled", false), subscribe.get("name", ""),
                    target.getName() + "." + method.name() + method.descriptor(), () -> new Binder.Opened(lookup,
                            method.handle()),
                    owner));
        }
        return out;
    }

    /**
     * The {@link Subscribe#name()} of a method {@link #scan} registered, for diagnostics.
     */
    static @Nullable String name(Object target, String declared, String method, Class<?> event) {
        for (Class<?> type = typeOf(target); type != null; type = type.getSuperclass()) {
            if (!type.getName().equals(declared)) {
                continue;
            }
            for (java.lang.reflect.Method candidate : declaredMethods(type)) {
                Subscribe subscribe = candidate.getDeclaredAnnotation(Subscribe.class);
                if (subscribe != null
                        && !subscribe.name().isEmpty()
                        && candidate.getName().equals(method)
                        && candidate.getParameterCount() == 1
                        && Space.listenable(candidate.getParameterTypes()[0]) == event) {
                    return subscribe.name();
                }
            }
            return null;
        }
        return null;
    }

    /**
     * Whether a method already met below overrides {@code method}. A package-private method is only overridden from
     * its own runtime package.
     */
    private static boolean overridden(Obj2ObjMultimap<String, Class<?>> seen, java.lang.reflect.Method method) {
        Class<?> declaring = method.getDeclaringClass();
        String signature = method.getName() + Arrays.toString(method.getParameterTypes());
        boolean packagePrivate = (method.getModifiers() & (Modifier.PUBLIC | Modifier.PROTECTED)) == 0;
        boolean overridden = false;
        for (Class<?> each : seen.get(signature)) {
            if (!packagePrivate
                    || each.getClassLoader() == declaring.getClassLoader()
                            && each.getPackageName().equals(declaring.getPackageName())) {
                overridden = true;
                break;
            }
        }
        seen.put(signature, declaring);
        return overridden;
    }

    private static Method method(Space space, MethodHandles.Lookup lookup, @Nullable Object target,
            java.lang.reflect.Method method, Subscribe subscribe, ModContainer owner) {
        Class<?>[] parameters = method.getParameterTypes();
        if (parameters.length != 1 || !Event.class.isAssignableFrom(parameters[0])) {
            throw new IllegalArgumentException(method + " must take a single event parameter");
        }
        Type generic = IGenericEvent.class.isAssignableFrom(parameters[0])
                && method.getGenericParameterTypes()[0] instanceof ParameterizedType parameterized
                ? parameterized.getActualTypeArguments()[0]
                : null;
        return method(space, target, method.getDeclaringClass(), method.getName(), MethodType.methodType(
                        method.getReturnType(), parameters),
                generic, subscribe.priority(), subscribe.receiveCanceled(), subscribe.name(), method.toGenericString(),
                () -> Binder.open(lookup, method), owner);
    }

    /**
     * @param type   takes a single event
     * @param source names the method in diagnostics
     */
    private static Method method(Space space, @Nullable Object target, Class<?> declaring, String method,
            MethodType type, @Nullable Type generic, byte priority, boolean receiveCanceled, String named,
            String source, Supplier<Binder.Opened> opened, ModContainer owner) {
        Class<?> event = Space.listenable(type.parameterType(0));
        boolean veto = type.returnType() == boolean.class;
        if (veto ? !Cancellable.class.isAssignableFrom(event) : type.returnType() != void.class) {
            throw new IllegalArgumentException(source + " must return void, or boolean on a Cancellable event");
        }
        Entry.Kind kind = veto ? Entry.Kind.VETO : Entry.Kind.CONSUMER;
        String name = named.isEmpty() ? null : Callbacks.checkName(named);
        EventRules.Registration rule = EventRules.registration(event, generic, owner.getModId(), kind,
                (target != null ? target.getClass() : declaring).getName(), declaring.getName(), method, name);
        if (rule != null && rule.disabled()) {
            return new Method(null, source);
        }
        Object callback = callback(opened.get(), declaring, target, veto);
        Entry entry = Entry.of(space.route(event), kind, rule == null ? priority : rule.priority(priority), callback,
                owner, receiveCanceled, generic, target != null ? target : declaring,
                declaring.getName() + "." + method, rule == null ? null : rule.subscriber());
        return new Method(entry, source);
    }

    /**
     * A {@link Consumer}, or a {@link Predicate} for a veto. A lookup with full privilege access in the declaring
     * class's loader spins a lambda class, anything else calls through the method handle.
     */
    private static Object callback(Binder.Opened opened, Class<?> declaring, @Nullable Object target, boolean veto) {
        MethodHandles.Lookup access = opened.lookup();
        MethodHandle handle = opened.handle();
        if (access.hasFullPrivilegeAccess() && access.lookupClass().getClassLoader() == declaring.getClassLoader()) {
            try {
                MethodHandle spun = Binder.spin(access, veto ? Predicate.class : Consumer.class,
                        veto ? "test" : "accept", veto ? PREDICATE : CONSUMER, handle,
                        target == null ? null : declaring);
                return target == null ? spun.invoke() : spun.invoke(target);
            } catch (LambdaConversionException unsupportedCaller) {
                // Falls through to the handle
            } catch (Throwable failure) {
                throw Sneaky.rethrow(failure);
            }
        }
        MethodHandle bound = (target == null ? handle : handle.bindTo(target)).asType(veto ? PREDICATE : CONSUMER);
        return veto
                ? (Predicate<Object>) event -> test(bound, event)
                : (Consumer<Object>) event -> accept(bound, event);
    }

    private static void accept(MethodHandle handle, Object event) {
        try {
            handle.invokeExact(event);
        } catch (Throwable e) {
            throw Sneaky.rethrow(e);
        }
    }

    private static boolean test(MethodHandle handle, Object event) {
        try {
            return (boolean) handle.invokeExact(event);
        } catch (Throwable e) {
            throw Sneaky.rethrow(e);
        }
    }

    /**
     * @param entry null for a listener events.json disabled
     */
    public record Method(@Nullable Entry entry, String source) { }

    /**
     * A static listener method, as the code index names it.
     *
     * @param annotation the method's {@link Subscribe} or Forge's {@code @SubscribeEvent}
     * @param generic    the type argument of a generic event parameter, or null when the parameter has none
     */
    public record Indexed(String name,
            String descriptor,
            MethodHandle handle,
            ClassInfo.Annotation annotation,
            @Nullable Class<?> generic) {

        public Class<?> event() {
            return handle.type().parameterType(0);
        }

    }

}
