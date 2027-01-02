/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.marshal;

import com.cleanroommc.cleanroom.util.BytesReader;
import com.cleanroommc.cleanroom.util.BytesWriter;
import com.cleanroommc.vectra.api.Vectra;
import com.cleanroommc.vectra.api.VectraKind;
import com.cleanroommc.vectra.api.VectraMetadata;
import com.cleanroommc.vectra.api.trait.ComparatorOrdered;
import com.cleanroommc.vectra.api.trait.CustomKeyed;
import com.cleanroommc.vectra.api.trait.IdentityKeyed;
import com.cleanroommc.vectra.api.trait.Immutable;
import com.cleanroommc.vectra.api.trait.Multimap;
import com.cleanroommc.vectra.api.trait.Sized;
import zone.rong.imaginebreaker.Index;

import com.google.common.base.Throwables;
import org.jspecify.annotations.Nullable;

import java.lang.classfile.ClassFile;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.LambdaConversionException;
import java.lang.invoke.LambdaMetafactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.AnnotatedArrayType;
import java.lang.reflect.AnnotatedParameterizedType;
import java.lang.reflect.AnnotatedType;
import java.lang.reflect.Array;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.SequencedCollection;
import java.util.SequencedMap;
import java.util.SequencedSet;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Finds the marshal for a type, deriving one for records, enums, arrays and collections.
 */
final class Derivation {

    private static final ClassValue<ClassEntry> RESOLVED = new ClassValue<>() {

        @Override
        protected ClassEntry computeValue(Class<?> type) {
            return new ClassEntry(type);
        }

    };
    private static final List<Class<?>> LISTS = List.of(Collection.class, SequencedCollection.class, List.class);
    private static final List<Class<?>> SETS = List.of(Set.class, SequencedSet.class, SortedSet.class,
            NavigableSet.class);
    private static final List<Class<?>> MAPS = List.of(Map.class, SequencedMap.class, SortedMap.class,
            NavigableMap.class);
    private static final Set<Class<?>> BUILT_IN = Set.of(Collection.class, SequencedCollection.class, List.class,
            Set.class, SequencedSet.class, SortedSet.class, NavigableSet.class, EnumSet.class, Map.class,
            SequencedMap.class, SortedMap.class, NavigableMap.class, EnumMap.class, Optional.class);
    private static final ClassValue<MethodHandle> CONSUMERS = new ClassValue<>() {

        @Override
        protected MethodHandle computeValue(Class<?> consumer) {
            var index = Index.get();
            var lookup = index.trustedLookup().in(Derivation.class);
            var accept = Arrays.stream(index.declaredMethods(consumer))
                    .filter(m -> m.getName().equals("accept"))
                    .findFirst()
                    .orElseThrow();
            MethodType sam = MethodType.methodType(accept.getReturnType(), accept.getParameterTypes());
            MethodType signature = sam.insertParameterTypes(0, BytesWriter.class);
            try {
                return LambdaMetafactory.metafactory(lookup, "accept", MethodType.methodType(consumer,
                                MethodHandle.class, BytesWriter.class),
                        sam, lookup.findVirtual(MethodHandle.class, "invokeExact", signature), sam)
                        .getTarget();
            } catch (ReflectiveOperationException | LambdaConversionException e) {
                throw new MarshalException(consumer.getName(), e);
            }
        }

    };

    private Derivation() { }

    @SuppressWarnings("unchecked")
    static <T> Marshal<T> register(Class<T> type, Marshal<T> marshal) {
        return (Marshal<T>) RESOLVED.get(type).register(marshal);
    }

    @SuppressWarnings("unchecked")
    static <T> Marshal<T> of(Class<T> type) {
        Marshals.init();
        return (Marshal<T>) resolve(type, null, type.getName());
    }

    @SuppressWarnings("unchecked")
    static <T> Marshal<T> of(Marshal.Type<T> token) {
        Marshals.init();
        return (Marshal<T>) resolve(token.type, token.type.getType().getTypeName());
    }

    private static Marshal<?> resolve(AnnotatedType annotated, String path) {
        Marshal<?> marshal = resolve(annotated.getType(), annotated, path);
        return annotated.isAnnotationPresent(Nullable.class) ? marshal.nullable() : marshal;
    }

    /**
     * @param annotated the same type with its annotations, which carries the {@code @Nullable}s of type arguments
     */
    private static Marshal<?> resolve(Type type, @Nullable AnnotatedType annotated, String path) {
        if (type instanceof Class<?> raw) {
            return RESOLVED.get(raw).resolve(annotated, path);
        }
        return switch (type) {
            case ParameterizedType parameterized ->
                    RESOLVED.get((Class<?>) parameterized.getRawType())
                            .parameterized(parameterized.getActualTypeArguments(), annotated, path);
            case GenericArrayType array -> array(erase(array, path), array.getGenericComponentType(), annotated, path);
            default -> throw new MarshalException(path + " is a " + type + ", which has no marshal");
        };
    }

    private static MethodHandle method(Class<?> type, String name, Class<?>... parameters)
            throws ReflectiveOperationException {
        return Index.get().trustedLookup().unreflect(type.getMethod(name, parameters));
    }

    /**
     * @param component the element type, generic for a {@code List<String>[]}
     */
    @SuppressWarnings("unchecked")
    private static Marshal<?> array(Class<?> type, Type component, @Nullable AnnotatedType annotated, String path) {
        AnnotatedType element = annotated instanceof AnnotatedArrayType array
                ? array.getAnnotatedGenericComponentType()
                : null;
        Marshal<Object> elements = (Marshal<Object>) (element == null
                ? resolve(component, null, path + "[]")
                : resolve(element, path + "[]"));
        Object[] empty = (Object[]) Array.newInstance(type.getComponentType(), 0);
        return Marshal.<Object>of((out, values) -> out.list(Arrays.asList((Object[]) values), elements),
                in -> in.list(elements).toArray(empty));
    }

    private static Class<?> erase(Type type, String path) {
        return switch (type) {
            case Class<?> raw -> raw;
            case ParameterizedType parameterized -> (Class<?>) parameterized.getRawType();
            case GenericArrayType array -> erase(array.getGenericComponentType(), path).arrayType();
            default -> throw new MarshalException(path + " is a " + type + ", which has no marshal");
        };
    }

    /**
     * Sorted types decode with natural ordering, and a comparator has no wire form.
     */
    private static <T> T naturallyOrdered(T value, @Nullable Object comparator, String path) {
        if (comparator != null) {
            throw new MarshalException(path + " is sorted by " + comparator + ", which needs an explicit marshal");
        }
        return value;
    }

    private static <K, V> Marshal<Map<K, V>> map(Marshal<K> keys, Marshal<V> values) {
        return Marshal.of((out, map) -> out.map(map, keys, values), in -> in.map(keys, values));
    }

    private static <E, C extends Collection<E>> Marshal<C> collection(Marshal<E> element, Function<List<E>, C> build) {
        return Marshal.of((out, values) -> out.list(values, element), in -> build.apply(in.list(element)));
    }

    /**
     * Whether a type argument or an array's element carries an annotation.
     * <p>
     * The type's own {@code @Nullable} is applied outside the shared marshal.
     */
    private static boolean annotatedInside(AnnotatedType type) {
        if (type instanceof AnnotatedParameterizedType parameterized) {
            for (AnnotatedType argument : parameterized.getAnnotatedActualTypeArguments()) {
                if (argument.getAnnotations().length > 0 || annotatedInside(argument)) {
                    return true;
                }
            }
        }
        if (type instanceof AnnotatedArrayType array) {
            AnnotatedType element = array.getAnnotatedGenericComponentType();
            return element.getAnnotations().length > 0 || annotatedInside(element);
        }
        return false;
    }

    /**
     * A hidden class in the record's nest that writes the component count, then every component in declaration order.
     * <p>
     * Primitives and non-null strings are read and written directly with {@link BytesReader} and {@link BytesWriter}.
     * Other components use marshals stored in static final fields initialized from the class data.
     * <p>
     * Reading keeps each component in a typed local and calls the canonical constructor once, nothing is boxed or collected.
     * Components past the written count take their {@link #absent} value.
     */
    @SuppressWarnings("unchecked")
    private static <R extends Record> Marshal<R> generate(Class<R> type) {
        RecordComponent[] components = type.getRecordComponents();

        ClassDesc record = desc(type);
        ClassDesc self = ClassDesc.of(type.getName() + "$$Marshal");
        ClassDesc marshal = desc(Marshal.class);
        ClassDesc writer = desc(BytesWriter.class);
        ClassDesc reader = desc(BytesReader.class);
        ClassDesc lookups = desc(MethodHandles.class);
        ClassDesc lookup = desc(MethodHandles.Lookup.class);

        MethodTypeDesc marshalMethod = MethodTypeDesc.of(ConstantDescs.CD_void, writer, ConstantDescs.CD_Object);
        MethodTypeDesc unmarshalMethod = MethodTypeDesc.of(ConstantDescs.CD_Object, reader);

        ClassDesc unmarshaller = desc(Unmarshaller.class);
        ClassDesc exception = desc(MarshalException.class);
        MethodTypeDesc absentMethod = MethodTypeDesc.of(ConstantDescs.CD_Object, reader);

        int length = components.length;
        Marshal<?>[] marshals = new Marshal<?>[length];
        Unmarshaller<?>[] absents = new Unmarshaller<?>[length];
        Class<?>[] types = new Class<?>[length];

        for (int i = 0; i < length; i++) {
            RecordComponent component = components[i];
            types[i] = component.getType();
            AnnotatedType annotated = component.getAnnotatedType();
            String path = type.getSimpleName() + "." + component.getName();
            if (!types[i].isPrimitive()
                    && (types[i] != String.class || annotated.isAnnotationPresent(Nullable.class))) {
                marshals[i] = resolve(annotated, path);
            }
            if (!types[i].isPrimitive()) {
                absents[i] = absent(annotated, marshals[i], path);
            }
        }
        Object[] data = new Object[length * 2];
        System.arraycopy(marshals, 0, data, 0, length);
        System.arraycopy(absents, 0, data, length, length);

        try {
            byte[] bytes = ClassFile.of().build(self, builder -> {

                builder.withFlags(ClassFile.ACC_FINAL | ClassFile.ACC_SYNTHETIC).withInterfaceSymbols(marshal);
                int constant = ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL;
                boolean fields = false;
                for (int i = 0; i < length; i++) {
                    if (marshals[i] != null) {
                        builder.withField("m" + i, marshal, constant);
                    }
                    if (absents[i] != null) {
                        builder.withField("a" + i, unmarshaller, constant);
                        fields = true;
                    }
                }
                if (fields) {
                    builder.withMethodBody(ConstantDescs.CLASS_INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_STATIC,
                            code -> {
                                MethodTypeDesc classData = MethodTypeDesc.of(ConstantDescs.CD_Object, lookup,
                                        ConstantDescs.CD_String, ConstantDescs.CD_Class);
                                code.invokestatic(lookups, "lookup", MethodTypeDesc.of(lookup))
                                        .ldc(ConstantDescs.DEFAULT_NAME)
                                        .ldc(ConstantDescs.CD_Object.arrayType())
                                        .invokestatic(lookups, "classData", classData)
                                        .checkcast(ConstantDescs.CD_Object.arrayType());
                                for (int i = 0; i < length; i++) {
                                    if (marshals[i] != null) {
                                        code.dup()
                                                .loadConstant(i)
                                                .aaload()
                                                .checkcast(marshal)
                                                .putstatic(self, "m" + i, marshal);
                                    }
                                    if (absents[i] != null) {
                                        code.dup()
                                                .loadConstant(length + i)
                                                .aaload()
                                                .checkcast(unmarshaller)
                                                .putstatic(self, "a" + i, unmarshaller);
                                    }
                                }
                                code.pop().return_();
                            });
                }

                builder.withMethodBody("marshal", marshalMethod, ClassFile.ACC_PUBLIC, code -> {
                    int value = code.allocateLocal(TypeKind.REFERENCE);
                    code.aload(2).checkcast(record).astore(value);
                    code.aload(1)
                            .loadConstant(length)
                            .invokevirtual(writer, "varUnsignedInt", MethodTypeDesc.of(writer, ConstantDescs.CD_int))
                            .pop();
                    for (int i = 0; i < components.length; i++) {
                        Class<?> component = types[i];
                        MethodTypeDesc accessor = MethodTypeDesc.of(desc(component));
                        if (marshals[i] != null) {
                            code.getstatic(self, "m" + i, marshal)
                                    .aload(1)
                                    .aload(value)
                                    .invokevirtual(record, components[i].getName(), accessor)
                                    .invokeinterface(marshal, "marshal", marshalMethod);
                        } else {
                            code.aload(1)
                                    .aload(value)
                                    .invokevirtual(record, components[i].getName(), accessor)
                                    .invokevirtual(writer, name(component), MethodTypeDesc.of(writer, desc(component)))
                                    .pop();
                        }
                    }
                    code.return_();
                });

                builder.withMethodBody("unmarshal", unmarshalMethod, ClassFile.ACC_PUBLIC, code -> {
                    int count = code.allocateLocal(TypeKind.INT);
                    code.aload(1)
                            .invokevirtual(reader, "varUnsignedInt", MethodTypeDesc.of(ConstantDescs.CD_int))
                            .istore(count)
                            .iload(count)
                            .loadConstant(length)
                            .invokestatic(ConstantDescs.CD_Integer, "compareUnsigned", MethodTypeDesc.of(
                                            ConstantDescs.CD_int, ConstantDescs.CD_int, ConstantDescs.CD_int))
                            .ifThen(Opcode.IFGT,
                                    newer -> newer.new_(exception)
                                            .dup()
                                            .ldc(type.getName()
                                                            + " has more components in its bytes than in this build, "
                                                            + "which is older than the one that wrote them")
                                            .invokespecial(exception, ConstantDescs.INIT_NAME, MethodTypeDesc.of(
                                                            ConstantDescs.CD_void, ConstantDescs.CD_String))
                                            .athrow());
                    int[] locals = new int[length];
                    for (int i = 0; i < length; i++) {
                        Class<?> component = types[i];
                        ClassDesc described = desc(component);
                        TypeKind kind = TypeKind.from(described);
                        int local = locals[i] = code.allocateLocal(kind);
                        int at = i;
                        code.iload(count).loadConstant(i).ifThenElse(Opcode.IF_ICMPGT, written -> {
                            if (marshals[at] != null) {
                                written.getstatic(self, "m" + at, marshal)
                                        .aload(1)
                                        .invokeinterface(marshal, "unmarshal", unmarshalMethod)
                                        .checkcast(described)
                                        .astore(local);
                            } else {
                                written.aload(1)
                                        .invokevirtual(reader, name(component), MethodTypeDesc.of(described))
                                        .storeLocal(kind, local);
                            }
                        }, missing -> {
                            if (absents[at] != null) {
                                missing.getstatic(self, "a" + at, unmarshaller)
                                        .aload(1)
                                        .invokeinterface(unmarshaller, "unmarshal", absentMethod)
                                        .checkcast(described);
                            } else {
                                switch (kind) {
                                    case LONG -> missing.lconst_0();
                                    case FLOAT -> missing.fconst_0();
                                    case DOUBLE -> missing.dconst_0();
                                    default -> missing.iconst_0();
                                }
                            }
                            missing.storeLocal(kind, local);
                        });
                    }
                    code.new_(record).dup();
                    for (int i = 0; i < length; i++) {
                        code.loadLocal(TypeKind.from(desc(types[i])), locals[i]);
                    }
                    MethodTypeDesc constructor = MethodType.methodType(void.class, types)
                            .describeConstable()
                            .orElseThrow();
                    code.invokespecial(record, ConstantDescs.INIT_NAME, constructor).areturn();
                });

            });

            Class<?> defined = Index.get()
                    .trustedLookup()
                    .in(type)
                    .defineHiddenClassWithClassData(bytes, data, true, MethodHandles.Lookup.ClassOption.NESTMATE)
                    .lookupClass();

            // The generated marshal needs no constructor
            return (Marshal<R>) Index.get().allocate(defined);
        } catch (IllegalAccessException | RuntimeException | LinkageError e) {
            // Later errors on the same type won't be rebuilt
            String message = type.getName() + " can't be derived";
            return Marshal.of((_, _) -> {
                throw new MarshalException(message, e);
            }, _ -> {
                throw new MarshalException(message, e);
            });
        }
    }

    /**
     * The value of a component that older bytes don't have. Null when nullable, empty for containers, or a failure
     * naming the component.
     *
     * @param marshal the component's marshal, null only for a non-null string
     */
    @SuppressWarnings({ "unchecked", "rawtypes" })
    private static Unmarshaller<?> absent(AnnotatedType annotated, @Nullable Marshal<?> marshal, String path) {
        if (annotated.isAnnotationPresent(Nullable.class)) {
            return _ -> null;
        }
        Type type = annotated.getType();
        Class<?> raw = erase(type, path);
        Object empty;
        if (raw.isArray()) {
            empty = Array.newInstance(raw.getComponentType(), 0);
        } else if (RESOLVED.get(raw).metadata != null) {
            var index = Index.get();
            var builder = index.declaredMethod(raw, "builder");
            empty = index.invoke(index.invoke(null, builder), index.declaredMethod(builder.getReturnType(), "build"));
        } else if (raw == Optional.class) {
            empty = Optional.empty();
        } else if (raw == EnumSet.class) {
            empty = EnumSet.noneOf((Class<Enum>) ((ParameterizedType) type).getActualTypeArguments()[0]);
        } else if (LISTS.contains(raw)) {
            empty = List.of();
        } else if (SETS.contains(raw)) {
            empty = Collections.emptyNavigableSet();
        } else if (MAPS.contains(raw)) {
            empty = Collections.emptyNavigableMap();
        } else if (raw == EnumMap.class) {
            empty = new EnumMap((Class<Enum>) ((ParameterizedType) type).getActualTypeArguments()[0]);
        } else {
            String message = path + " is missing from bytes an older build wrote, and has no default. Make it "
                    + "@Nullable and default it in the compact constructor";
            return _ -> {
                throw new MarshalException(message);
            };
        }
        // Read back through the marshal, so each read gets a fresh value of the type a full read builds
        // Encoding waits for a read, as a registered marshal may refuse the empty value
        Marshal<Object> typed = (Marshal<Object>) marshal;
        return _ -> typed.fromBytes(typed.toBytes(empty));
    }

    private static ClassDesc desc(Class<?> type) {
        return type.describeConstable().orElseThrow();
    }

    private static String name(Class<?> type) {
        return type == String.class ? "text" : type.getName() + "Value";
    }

    private static final class ClassEntry {

        private final Class<?> type;
        private final @Nullable VectraMetadata metadata;

        private boolean derived;
        private volatile @Nullable Marshal<?> marshal;

        private ClassEntry(Class<?> type) {
            this.type = type;
            this.metadata = Vectra.class.isAssignableFrom(type)
                    ? type.getDeclaredAnnotation(VectraMetadata.class)
                    : null;
        }

        private Marshal<?> resolve(@Nullable AnnotatedType annotated, String path) {
            if (annotated != null && annotatedInside(annotated)) {
                return lookup(annotated, path);
            }
            Marshal<?> cached = marshal;
            if (cached != null) {
                return cached;
            }
            Marshal<?> found = lookup(annotated, path);
            return ComparatorOrdered.class.isAssignableFrom(type) ? found : cache(found);
        }

        @SuppressWarnings({ "unchecked", "rawtypes" })
        private Marshal<?> lookup(@Nullable AnnotatedType annotated, String path) {
            boolean objectTyped = type.isArray() && !type.getComponentType().isPrimitive();
            Marshal<?> registered = registered(type.isRecord() || type.isEnum() || objectTyped);
            if (registered != null) {
                return registered;
            }
            if (type.isRecord()) {
                return new RecordMarshal(type);
            }
            if (type.isEnum()) {
                return Marshal.constant((Class<Enum>) type);
            }
            if (objectTyped) {
                return array(type, type.getComponentType(), annotated, path);
            }
            if (metadata != null) {
                Marshal<?> candidate = vectra(path);
                registered = registered(true);
                return registered != null ? registered : candidate;
            }
            throw new MarshalException(path + " is a " + type.getName()
                            + ", which has no marshal. A record derives its own, and any other type "
                            + "needs registration during MarshalRegistryEvent");
        }

        @SuppressWarnings({ "unchecked", "rawtypes" })
        private Marshal<?> parameterized(Type[] arguments, @Nullable AnnotatedType annotated, String path) {
            if (metadata == null && !BUILT_IN.contains(type)) {
                return lookup(annotated, path);
            }
            Marshal<?> registered = registered(true);
            if (registered != null) {
                return registered;
            }
            AnnotatedType[] annotatedArguments = annotated instanceof AnnotatedParameterizedType parameterized
                    ? parameterized.getAnnotatedActualTypeArguments()
                    : null;
            Marshal<Object>[] parts = new Marshal[arguments.length];
            for (int i = 0; i < arguments.length; i++) {
                String at = path + "<" + i + ">";
                parts[i] = (Marshal<Object>) (annotatedArguments == null
                        ? Derivation.resolve(arguments[i], null, at)
                        : Derivation.resolve(annotatedArguments[i], at));
            }
            if (metadata != null) {
                return vectra(path, parts);
            }
            if (LISTS.contains(type)) {
                return collection(parts[0], Function.identity());
            }
            if (type == Set.class || type == SequencedSet.class) {
                return collection(parts[0],
                        values -> Collections.unmodifiableSequencedSet(new LinkedHashSet<>(values)));
            }
            if (type == SortedSet.class || type == NavigableSet.class) {
                Marshal<SortedSet<Object>> sorted = collection(parts[0],
                        values -> Collections.unmodifiableNavigableSet(new TreeSet<>(values)));
                return Marshal.of((out, set) -> sorted.marshal(out, naturallyOrdered(set, set.comparator(), path)),
                        sorted::unmarshal);
            }
            if (type == EnumSet.class) {
                Class<Enum> element = (Class<Enum>) arguments[0];
                if (RESOLVED.get(element).registered(false) == null) {
                    return Marshal.<EnumSet>of((out, set) -> out.constants(set, element), in -> in.constants(element));
                }
                return collection(parts[0], values -> {
                    EnumSet set = EnumSet.noneOf(element);
                    set.addAll(values);
                    return set;
                });
            }
            if (type == Map.class || type == SequencedMap.class) {
                return map(parts[0], parts[1]);
            }
            if (type == SortedMap.class || type == NavigableMap.class) {
                return map(parts[0], parts[1]).xmap(map -> Collections.unmodifiableNavigableMap(new TreeMap<>(map)),
                        map -> naturallyOrdered(map, ((SortedMap<?, ?>) map).comparator(), path));
            }
            if (type == EnumMap.class) {
                Class<Enum> key = (Class<Enum>) arguments[0];
                return map(parts[0], parts[1]).xmap(map -> {
                            EnumMap copy = new EnumMap(key);
                            copy.putAll(map);
                            return copy;
                        },
                        map -> map);
            }
            // A present Optional never holds null, so a @Nullable argument's flag already covers empty
            boolean flagged = annotatedArguments != null && annotatedArguments[0].isAnnotationPresent(Nullable.class);
            Marshal<Object> value = flagged ? parts[0] : parts[0].nullable();
            return value.xmap(Optional::ofNullable, optional -> optional.orElse(null));
        }

        private Marshal<?> vectra(String path, Marshal<?>... parts) {
            VectraKind kind = metadata.kind();
            boolean multi = kind == VectraKind.MULTIMAP;
            try {
                Class<?>[] slots = switch (kind) {
                    case COLLECTION, LIST, SET, SEQUENCE, PRIORITY_QUEUE -> new Class<?>[] { metadata.valueType() };
                    case MAP, BIMAP, MULTIMAP -> new Class<?>[] { metadata.keyType(), metadata.valueType() };
                    case TABLE -> new Class<?>[] { metadata.keyType(), metadata.columnType(), metadata.valueType() };
                };
                var index = Index.get();
                MethodHandle forEach = index.trustedLookup()
                        .unreflect(Arrays.stream(type.getMethods())
                                        .filter(m -> m.getName().equals("forEach"))
                                        .findFirst()
                                        .orElseThrow());
                Class<?> consumer = forEach.type().parameterType(1);
                MethodHandle factory = method(type, multi ? "list" : "builder");
                Class<?> target = factory.type().returnType();
                MethodHandle add = method(target, slots.length == 1 ? "add" : "put", slots);
                MethodHandle finish = multi ? method(type, "copyOf", type) : method(target, "build");

                // Compose one native forEach callback
                // Each slot writes directly from its primitive or object argument
                MethodType sam = MethodType.methodType(void.class, slots).erase();
                MethodType signature = sam.insertParameterTypes(0, BytesWriter.class);
                MethodHandle write = MethodHandles.empty(signature);
                MethodHandle[] readers = new MethodHandle[slots.length];
                int argument = 0;
                for (int i = 0; i < slots.length; i++) {
                    Class<?> slot = slots[i];
                    MethodHandle writer;
                    if (slot.isPrimitive()) {
                        String name = slot.getName() + "Value";
                        readers[i] = method(BytesReader.class, name);
                        writer = method(BytesWriter.class, name, slot);
                    } else {
                        if (slot == Object.class && argument == parts.length) {
                            throw new MarshalException(path + " needs type arguments for " + type.getSimpleName());
                        }
                        Marshal<?> part = slot == Object.class ? parts[argument++] : Marshal.of(slot);
                        readers[i] = method(Unmarshaller.class, "unmarshal", BytesReader.class)
                                .bindTo(part)
                                .asType(MethodType.methodType(slot, BytesReader.class));
                        writer = method(Marshaller.class, "marshal", BytesWriter.class, Object.class).bindTo(part);
                    }
                    writer = writer.asType(MethodType.methodType(void.class, BytesWriter.class, sam.parameterType(i)));
                    write = MethodHandles.foldArguments(MethodHandles.permuteArguments(writer, signature, 0, i + 1),
                            write);
                }
                MethodHandle callback = CONSUMERS.get(consumer).bindTo(write);
                MethodHandle traverse = MethodHandles.filterArguments(forEach, 1, callback)
                        .asType(MethodType.methodType(void.class, Object.class, BytesWriter.class));

                // Read the slots left to right from the same stream before inserting the entry
                int[] arguments = new int[slots.length + 1];
                Arrays.fill(arguments, 1, arguments.length, 1);
                MethodHandle insert = MethodHandles.permuteArguments(MethodHandles.filterArguments(add, 1, readers),
                        MethodType.methodType(add.type().returnType(), target, BytesReader.class), arguments)
                        .asType(MethodType.methodType(void.class, Object.class, BytesReader.class));

                Marshaller<Object> writeEntries = (out, values) -> {
                    try {
                        out.varUnsignedInt(((Sized) values).size());
                        traverse.invokeExact(values, out);
                    } catch (Throwable e) {
                        Throwables.throwIfUnchecked(e);
                        throw new MarshalException(path, e);
                    }
                };
                BiFunction<BytesReader, MethodHandle, Object> readEntries = (in, createValues) -> {
                    int entries = in.entries();
                    try {
                        Object values = createValues.invoke();
                        for (int i = 0; i < entries; i++) {
                            insert.invokeExact(values, in);
                        }
                        return values;
                    } catch (Throwable e) {
                        Throwables.throwIfUnchecked(e);
                        throw new MarshalException(path, e);
                    }
                };
                Function<Object, Object> build = values -> {
                    try {
                        return finish.invoke(values);
                    } catch (Throwable e) {
                        Throwables.throwIfUnchecked(e);
                        throw new MarshalException(path, e);
                    }
                };

                if (multi) {
                    MethodHandle set = metadata.valueType() == boolean.class ? null : method(type, "set");
                    return Marshal.of((out, values) -> {
                        out.booleanValue(values instanceof Immutable)
                                .booleanValue(((Multimap) values).hasDistinctValues());
                        writeEntries.marshal(out, values);
                    }, in -> {
                        boolean immutable = in.booleanValue();
                        MethodHandle createValues = in.booleanValue() ? set : factory;
                        if (createValues == null) {
                            throw new MarshalException(path + " does not support set multimaps");
                        }
                        Object values = readEntries.apply(in, createValues);
                        return immutable ? build.apply(values) : values;
                    });
                }

                Unmarshaller<Object> readValues = in -> build.apply(readEntries.apply(in, factory));
                if (ComparatorOrdered.class.isAssignableFrom(type)) {
                    return Marshal.of((out, values) -> writeEntries.marshal(out, naturallyOrdered(values,
                                            ((ComparatorOrdered<?>) values).comparator(), path)),
                            readValues);
                }
                if (kind == VectraKind.MAP
                        || kind == VectraKind.BIMAP
                        || kind == VectraKind.COLLECTION
                        || kind == VectraKind.SET) {
                    return Marshal.of((out, values) -> {
                                if (values instanceof IdentityKeyed) {
                                    throw new MarshalException(type.getName()
                                                    + " uses identity equality and needs an explicit marshal");
                                }
                                if (values instanceof CustomKeyed<?>) {
                                    throw new MarshalException(type.getName()
                                                    + " uses a custom hash strategy and needs an explicit marshal");
                                }
                                if (values instanceof ComparatorOrdered<?> ordered) {
                                    naturallyOrdered(values, ordered.comparator(), type.getName());
                                }
                                writeEntries.marshal(out, values);
                            },
                            readValues);
                }
                return Marshal.of(writeEntries, readValues);
            } catch (Throwable e) {
                Throwables.throwIfUnchecked(e);
                throw new MarshalException(path + " can't be derived", e);
            }
        }

        private synchronized Marshal<?> register(Marshal<?> candidate) {
            if (derived) {
                throw new IllegalStateException(type.getName() + " was derived before its marshal was registered");
            }
            return cache(candidate);
        }

        private synchronized Marshal<?> cache(Marshal<?> candidate) {
            if (marshal == null) {
                marshal = candidate;
            }
            return marshal;
        }

        private synchronized @Nullable Marshal<?> registered(boolean deriving) {
            if (marshal == null && deriving) {
                derived = true;
            }
            return derived ? null : marshal;
        }

    }

    /**
     * Writes an ordinal, and folds null into it when nullable.
     */
    record Constant<E extends Enum<E>>(Class<E> type) implements Marshal<E> {

        @Override
        public void marshal(BytesWriter out, E value) {
            out.constant(value);
        }

        @Override
        public E unmarshal(BytesReader in) {
            return in.constant(type);
        }

        @Override
        public Marshal<@Nullable E> nullable() {
            return Marshal.of(BytesWriter::nullableConstant, in -> in.nullableConstant(type));
        }

    }

    /**
     * Generates its class on first use, so records may refer to each other or to themselves.
     */
    private static final class RecordMarshal<R extends Record> implements Marshal<R> {

        private final Class<R> type;

        private volatile @Nullable Marshal<R> generated;

        RecordMarshal(Class<R> type) {
            this.type = type;
        }

        @Override
        public void marshal(BytesWriter out, R value) {
            try {
                generated().marshal(out, value);
            } catch (RuntimeException e) {
                throw MarshalException.wrap(e, type.getName() + " couldn't be marshalled");
            }
        }

        @Override
        public R unmarshal(BytesReader in) {
            try {
                return generated().unmarshal(in);
            } catch (RuntimeException e) {
                throw MarshalException.wrap(e,
                        type.getName() + " couldn't be built from its bytes, at byte " + in.position());
            }
        }

        private Marshal<R> generated() {
            Marshal<R> generated = this.generated;
            if (generated != null) {
                return generated;
            }
            synchronized (this) {
                generated = this.generated;
                if (generated == null) {
                    this.generated = generated = generate(type);
                }
                return generated;
            }
        }

    }

}
