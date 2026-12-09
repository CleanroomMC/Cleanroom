/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.unify;

import com.cleanroommc.cleanroom.unify.Unification.Unified;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.multimap.objs.Obj2ObjMultimap;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import org.jspecify.annotations.Nullable;

import net.minecraft.item.ItemStack;
import net.minecraft.launchwrapper.Launch;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * Points the outputs of other mods' machines at main elements in place, tracking written values in an
 * {@link OriginalSnapshot} so reloads swap outputs and disabling unification restores originals while keeping edits
 * made by other mods. Additions and removals run only at {@link #startup}.
 */
public final class MachineRecipes {

    private static final ClassValue<Members> MEMBERS = new ClassValue<>() {

        @Override
        protected Members computeValue(Class<?> type) {
            Obj2ObjOrderedMap<String, Field> fields = Obj2ObjMap.linked();
            for (Class<?> each = type; each != null && each != Object.class; each = each.getSuperclass()) {
                for (Field found : Index.get().declaredFields(each)) {
                    fields.putIfAbsent(found.getName(), found);
                }
            }
            Obj2ObjMultimap<String, Call> methods = Obj2ObjMultimap.list();
            for (Method method : type.getMethods()) {
                methods.put(method.getName(), new Call(method));
            }
            return new Members(Collections.unmodifiableMap(fields.asMap()), methods);
        }

    };

    private final @Nullable Unification unification;
    private final OriginalSnapshot originals;
    private final boolean startup;
    private final ImagineBreaker breaker = Index.get();

    int changed;
    private int written;

    MachineRecipes(@Nullable Unification unification, OriginalSnapshot originals, boolean startup) {
        this.unification = unification;
        this.originals = originals;
        this.startup = startup;
    }

    public static @Nullable Object get(Object holder, String name) {
        return Index.get().get(holder instanceof Class<?> ? null : holder, requireField(holder, name));
    }

    public static void set(Object holder, String name, @Nullable Object value) {
        Index.get().set(holder instanceof Class<?> ? null : holder, requireField(holder, name), value);
    }

    public static @Nullable Field field(Class<?> type, String name) {
        return MEMBERS.get(type).fields().get(name);
    }

    public static @Nullable Object call(Object holder, String name, Object... args) {
        Class<?> type = holder instanceof Class<?> owner ? owner : holder.getClass();
        Object target = holder instanceof Class<?> ? null : holder;
        for (Call call : MEMBERS.get(type).methods().get(name)) {
            if (call.accepts(args)) {
                return call.invoke(target, args);
            }
        }
        throw new IllegalStateException(type.getName() + " has no method " + name);
    }

    public static @Nullable Object callDeclared(Object holder, String name, Class<?>[] params, Object... args) {
        Class<?> type = holder instanceof Class<?> owner ? owner : holder.getClass();
        ImagineBreaker breaker = Index.get();
        for (Class<?> each = type; each != null && each != Object.class; each = each.getSuperclass()) {
            Method method = breaker.declaredMethod(each, name, params);
            if (method != null) {
                return breaker.invoke(holder instanceof Class<?> ? null : holder, method, args);
            }
        }
        throw new IllegalStateException(type.getName() + " has no method " + name);
    }

    public static Object construct(Class<?> type, Class<?>[] params, Object... args) {
        ImagineBreaker breaker = Index.get();
        return breaker.newInstance(breaker.declaredConstructor(type, params), args);
    }

    @SuppressWarnings("unchecked")
    public static void rehash(Set<?> recipes) {
        List<Object> all = new ArrayList<>(recipes);
        recipes.clear();
        ((Set<Object>) recipes).addAll(all);
    }

    public static Class<?> type(String name) {
        try {
            return Class.forName(name, true, Launch.classLoader);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("Couldn't find " + name, e);
        }
    }

    public static boolean present(String name) {
        return Launch.classLoader.getResource(name.replace('.', '/') + ".class") != null;
    }

    private static Field requireField(Object holder, String name) {
        Class<?> type = holder instanceof Class<?> owner ? owner : holder.getClass();
        Field field = field(type, name);
        if (field == null) {
            throw new IllegalStateException(type.getName() + " has no field " + name);
        }
        return field;
    }

    private static Iterable<?> iterate(Object recipes) {
        return switch (recipes) {
            case Map<?, ?> map -> map.values();
            case Object[] array -> Arrays.asList(array);
            case Iterable<?> iterable -> iterable;
            default -> throw new IllegalStateException("Can't walk " + recipes.getClass().getName());
        };
    }

    private static boolean sameEntries(Map<?, ?> a, Map<?, ?> b) {
        if (a.size() != b.size()) {
            return false;
        }
        var left = a.entrySet().iterator();
        for (Map.Entry<?, ?> right : b.entrySet()) {
            Map.Entry<?, ?> entry = left.next();
            if (entry.getKey() != right.getKey() || !Objects.equals(entry.getValue(), right.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static ItemStack held(Object holder) {
        return holder instanceof ItemStack stack ? stack : (ItemStack) call(holder, "getStack");
    }

    public @Nullable Unification unification() {
        return unification;
    }

    public boolean startup() {
        return startup;
    }

    public int written() {
        return written;
    }

    /**
     * Unifies the outputs of every recipe in a static field of the class called {@code owner}.
     */
    public void table(String owner, String table, String... fields) {
        each(get(type(owner), table), fields);
    }

    public void each(@Nullable Object recipes, String... fields) {
        if (recipes != null) {
            for (Object recipe : iterate(recipes)) {
                outputs(recipe, fields);
            }
        }
    }

    public boolean outputs(@Nullable Object holder, String... fields) {
        return outputs(holder, this::main, fields);
    }

    private boolean outputs(@Nullable Object holder, UnaryOperator<ItemStack> mapper, String... fields) {
        if (holder == null) {
            return false;
        }
        int before = written;
        for (String name : fields) {
            Field field = field(holder.getClass(), name);
            if (field == null) {
                continue;
            }
            Object current = breaker.get(holder, field);
            Object next = remap(current, mapper);
            if (next != current) {
                breaker.set(holder, field, next);
            }
        }
        return written != before;
    }

    public ItemStack main(ItemStack original) {
        if (unification == null) {
            return original;
        }
        ItemStack main = unification.main(original);
        if (main != original) {
            changed++;
        }
        return main;
    }

    public boolean keys(Object holder, String name) {
        Field field = field(holder.getClass(), name);
        Map<?, ?> current = (Map<?, ?>) breaker.get(holder, field);
        if (current == null) {
            return false;
        }
        Map<ItemStack, Object> mains = new LinkedHashMap<>();
        boolean same = true;
        boolean unified = false;
        for (Map.Entry<?, ?> entry : current.entrySet()) {
            ItemStack stack = (ItemStack) entry.getKey();
            ItemStack next = swap(stack);
            same &= next == stack;
            unified |= originals.original(next) != next;
            mains.put(next, entry.getValue());
        }
        if (same) {
            return false;
        }
        Map<?, ?> original = (Map<?, ?>) originals.original(current);
        Map<?, ?> next = sameEntries(original, mains) ? original : mains;
        originals.replaced(unified ? original : next, current, next);
        breaker.set(holder, field, next);
        return true;
    }

    public void values(Map<?, ?> map) {
        values(map, _ -> false);
    }

    @SuppressWarnings("unchecked")
    public void values(Map<?, ?> map, Predicate<ItemStack> kept) {
        ((Map<Object, Object>) map).replaceAll((_, value) -> value instanceof ItemStack stack
                ? swap(stack, original -> kept.test(original) ? original : main(original))
                : value);
    }

    public void holding(@Nullable Object holder, @Nullable Object output) {
        if (holder == null || !(output instanceof ItemStack held)) {
            return;
        }
        for (Field field : MEMBERS.get(holder.getClass()).fields().values()) {
            if (field.getType() == ItemStack.class
                    && !Modifier.isStatic(field.getModifiers())
                    && breaker.get(holder, field) == output) {
                ItemStack next = swap(held);
                if (next != held) {
                    breaker.set(holder, field, next);
                }
                return;
            }
        }
    }

    public void wrapped(Object holder, String name, String setter) {
        Object current = get(holder, name);
        if (current == null) {
            return;
        }
        Object original = originals.original(current);
        ItemStack stack = held(original);
        ItemStack main = main(stack);
        if (main == stack) {
            if (current != original) {
                set(holder, name, original);
                originals.replaced(original, current, original);
                written++;
            }
        } else if (current == original || !ItemStack.areItemStacksEqual(held(current), main)) {
            callDeclared(holder, setter, new Class<?>[] { ItemStack.class }, main);
            originals.replaced(original, current, get(holder, name));
            written++;
        }
    }

    public boolean primaryOutputs(Object recipe, String... fields) {
        if (unification != null && unification.rules().unidict()) {
            Field primary = field(recipe.getClass(), fields[0]);
            if (primary == null || label(originals.original(breaker.get(recipe, primary))) == null) {
                if (!originals.isEmpty()) {
                    outputs(recipe, UnaryOperator.identity(), fields);
                }
                return false;
            }
        }
        outputs(recipe, fields);
        return true;
    }

    public @Nullable Unified label(@Nullable Object stack) {
        return unification != null && stack instanceof ItemStack held ? unification.of(held) : null;
    }

    public ItemStack swap(ItemStack current) {
        return swap(current, this::main);
    }

    private ItemStack swap(ItemStack current, UnaryOperator<ItemStack> main) {
        ItemStack next = originals.swap(current, main);
        if (next != current) {
            written++;
        }
        return next;
    }

    private @Nullable Object remap(@Nullable Object current, UnaryOperator<ItemStack> mapper) {
        return switch (current) {
            case ItemStack stack -> swap(stack, mapper);
            case ItemStack[] stacks -> {
                for (int i = 0; i < stacks.length; i++) {
                    if (stacks[i] != null) {
                        stacks[i] = swap(stacks[i], mapper);
                    }
                }
                yield stacks;
            }
            case Optional<?> optional when optional.orElse(null) instanceof ItemStack stack -> {
                ItemStack next = swap(stack, mapper);
                yield next == stack ? optional : Optional.of(next);
            }
            case List<?> list -> {
                @SuppressWarnings("unchecked") List<Object> into = (List<Object>) list;
                for (int i = 0; i < into.size(); i++) {
                    if (into.get(i) instanceof ItemStack stack) {
                        ItemStack next = swap(stack, mapper);
                        if (next != stack) {
                            try {
                                into.set(i, next);
                            } catch (UnsupportedOperationException _) {
                                into = new ArrayList<>(into);
                                into.set(i, next);
                            }
                        }
                    }
                }
                yield into;
            }
            case null, default -> current;
        };
    }

    private record Members(Map<String, Field> fields, Obj2ObjMultimap<String, Call> methods) { }

    private static final class Call {

        private final Method method;
        private final Class<?>[] parameters;

        private volatile @Nullable MethodHandle handle;

        Call(Method method) {
            this.method = method;
            parameters = MethodType.methodType(void.class, method.getParameterTypes()).wrap().parameterArray();
        }

        boolean accepts(Object[] args) {
            if (parameters.length != args.length) {
                return false;
            }
            for (int i = 0; i < args.length; i++) {
                if (args[i] != null && !parameters[i].isInstance(args[i])) {
                    return false;
                }
            }
            return true;
        }

        @Nullable
        Object invoke(@Nullable Object receiver, Object[] args) {
            try {
                MethodHandle target = handle;
                if (target == null) {
                    target = Index.get().trustedLookup().unreflect(method).asFixedArity();
                    if (Modifier.isStatic(method.getModifiers())) {
                        target = MethodHandles.dropArguments(target, 0, Object.class);
                    }
                    target = target.asSpreader(Object[].class, parameters.length)
                            .asType(MethodType.methodType(Object.class, Object.class, Object[].class));
                    handle = target;
                }
                return target.invokeExact(receiver, args);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable e) {
                throw new RuntimeException(e);
            }
        }

    }

}
