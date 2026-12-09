/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.transform;

import com.cleanroommc.cleanroom.util.Named;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Provides helpers for descriptors, internal names and local slots. Its API uses no ASM, {@code java.lang.constant} or
 * {@code java.lang.classfile} types.
 * <p>
 * {@link ClassConstant}, {@link MethodTypeConstant} and {@link MethodHandle} are for {@code LDC} and
 * {@code invokedynamic}, where a plain {@link String} would mean a string literal.
 */
public final class Descriptor {

    public static final String VOID = "V";
    public static final String BOOLEAN = "Z";
    public static final String BYTE = "B";
    public static final String CHAR = "C";
    public static final String SHORT = "S";
    public static final String INT = "I";
    public static final String LONG = "J";
    public static final String FLOAT = "F";
    public static final String DOUBLE = "D";
    public static final String OBJECT = "Ljava/lang/Object;";
    public static final String STRING = "Ljava/lang/String;";
    public static final String CLASS = "Ljava/lang/Class;";
    public static final String VOID_METHOD = "()V";
    public static final String INIT = "<init>";
    public static final String CLINIT = "<clinit>";

    private Descriptor() { }

    /**
     * Converts a binary name ({@code a.b.C}), internal name ({@code a/b/C}), primitive descriptor ({@code I}),
     * object descriptor ({@code La/b/C;}), or array descriptor ({@code [I}) to a JVM type descriptor string.
     */
    public static String type(String nameOrDescriptor) {
        if (nameOrDescriptor.isEmpty()) {
            throw new IllegalArgumentException("Empty class name or descriptor");
        }
        char first = nameOrDescriptor.charAt(0);
        if (first == '[') {
            return nameOrDescriptor.replace('.', '/');
        }
        if (first == 'L' && nameOrDescriptor.endsWith(";")) {
            return nameOrDescriptor.replace('.', '/');
        }
        if (nameOrDescriptor.length() == 1 && isPrimitiveChar(first)) {
            return nameOrDescriptor;
        }
        return "L" + nameOrDescriptor.replace('.', '/') + ";";
    }

    /**
     * Converts a binary name ({@code a.b.C}), internal name ({@code a/b/C}), object descriptor ({@code La/b/C;}),
     * or array descriptor ({@code [I}) to a JVM internal name ({@code a/b/C} or {@code [I}).
     */
    public static String internalName(String nameOrDescriptor) {
        if (nameOrDescriptor.isEmpty()) {
            throw new IllegalArgumentException("Empty class name or descriptor");
        }
        char first = nameOrDescriptor.charAt(0);
        if (first == '[') {
            return nameOrDescriptor.replace('.', '/');
        }
        if (first == 'L' && nameOrDescriptor.endsWith(";")) {
            return nameOrDescriptor.substring(1, nameOrDescriptor.length() - 1).replace('.', '/');
        }
        return nameOrDescriptor.replace('.', '/');
    }

    /**
     * Returns an array descriptor with one extra dimension around {@code component}.
     */
    public static String arrayOf(String component) {
        return "[" + type(component);
    }

    /**
     * Returns an array descriptor with {@code rank} extra dimensions around {@code component}.
     */
    public static String arrayOf(String component, int rank) {
        if (rank < 1) {
            throw new IllegalArgumentException("Array rank must be >= 1: " + rank);
        }
        return "[".repeat(rank) + type(component);
    }

    /**
     * Builds a JVM method descriptor {@code (params...)returnType}, accepting internal names, binary names,
     * or descriptors for every argument.
     */
    public static String method(String returnType, String... paramTypes) {
        StringBuilder sb = new StringBuilder(paramTypes.length * 16 + 16);
        sb.append('(');
        for (String param : paramTypes) {
            sb.append(type(param));
        }
        sb.append(')').append(type(returnType));
        return sb.toString();
    }

    public static String voidMethod(String... paramTypes) {
        return method(VOID, paramTypes);
    }

    public static String booleanMethod(String... paramTypes) {
        return method(BOOLEAN, paramTypes);
    }

    public static String intMethod(String... paramTypes) {
        return method(INT, paramTypes);
    }

    /**
     * Inserts {@code paramType} (internal name, binary name, or descriptor) as the first parameter of
     * {@code methodDescriptor}.
     */
    public static String prependParameter(String methodDescriptor, String paramType) {
        if (methodDescriptor.isEmpty() || methodDescriptor.charAt(0) != '(') {
            throw new IllegalArgumentException("Invalid method descriptor: " + methodDescriptor);
        }
        return "(" + type(paramType) + methodDescriptor.substring(1);
    }

    public static boolean isPrimitive(String descriptor) {
        return descriptor.length() == 1 && isPrimitiveChar(descriptor.charAt(0));
    }

    public static boolean isCategoryTwo(String descriptor) {
        return descriptor.length() == 1 && (descriptor.charAt(0) == 'J' || descriptor.charAt(0) == 'D');
    }

    /**
     * Returns the JVM stack/local slot width: 0 for {@code V}, 2 for {@code J}/{@code D}, 1 otherwise.
     */
    public static int slotSize(String descriptor) {
        if (descriptor.length() != 1) {
            return 1;
        }
        return switch (descriptor.charAt(0)) {
            case 'V' -> 0;
            case 'J', 'D' -> 2;
            default -> 1;
        };
    }

    /**
     * Returns the return type descriptor portion of a JVM method descriptor.
     */
    public static String returnType(String methodDescriptor) {
        int close = methodDescriptor.lastIndexOf(')');
        if (close < 0 || close + 1 >= methodDescriptor.length()) {
            throw new IllegalArgumentException("Invalid method descriptor: " + methodDescriptor);
        }
        return methodDescriptor.substring(close + 1);
    }

    /**
     * Counts logical parameters in a JVM method descriptor.
     */
    public static int parameterCount(String methodDescriptor) {
        int i = 1;
        int count = 0;
        int len = methodDescriptor.length();
        while (i < len && methodDescriptor.charAt(i) != ')') {
            i = advanceTypeEnd(methodDescriptor, i);
            count++;
        }
        return count;
    }

    /**
     * Parses all parameter type descriptors from a JVM method descriptor.
     */
    public static List<String> parameterTypes(String methodDescriptor) {
        List<String> out = new ArrayList<>();
        int i = 1;
        int len = methodDescriptor.length();
        while (i < len && methodDescriptor.charAt(i) != ')') {
            int end = advanceTypeEnd(methodDescriptor, i);
            out.add(methodDescriptor.substring(i, end));
            i = end;
        }
        return out;
    }

    /**
     * Returns the descriptor of logical parameter {@code logicalIndex}.
     */
    public static String parameterType(String methodDescriptor, int logicalIndex) {
        int start = parameterStart(methodDescriptor, logicalIndex);
        return methodDescriptor.substring(start, advanceTypeEnd(methodDescriptor, start));
    }

    /**
     * Returns the local variable slot holding logical parameter {@code logicalIndex}, accounting for {@code this}
     * on instance methods and category-2 {@code long}/{@code double} parameters.
     */
    public static int parameterSlot(String methodDescriptor, boolean isStatic, int logicalIndex) {
        return slots(methodDescriptor, isStatic, parameterStart(methodDescriptor, logicalIndex));
    }

    /**
     * Returns the total number of local variable slots occupied by {@code this} (if instance) and all parameters.
     */
    public static int totalParameterSlots(String methodDescriptor, boolean isStatic) {
        return slots(methodDescriptor, isStatic, methodDescriptor.length());
    }

    public static String boxedType(String primitiveDescriptor) {
        return switch (primitiveDescriptor) {
            case BOOLEAN -> "Ljava/lang/Boolean;";
            case BYTE -> "Ljava/lang/Byte;";
            case SHORT -> "Ljava/lang/Short;";
            case CHAR -> "Ljava/lang/Character;";
            case INT -> "Ljava/lang/Integer;";
            case LONG -> "Ljava/lang/Long;";
            case FLOAT -> "Ljava/lang/Float;";
            case DOUBLE -> "Ljava/lang/Double;";
            case VOID -> "Ljava/lang/Void;";
            default -> primitiveDescriptor;
        };
    }

    public static String unboxedType(String boxedDescriptor) {
        return switch (boxedDescriptor) {
            case "Ljava/lang/Boolean;" -> BOOLEAN;
            case "Ljava/lang/Byte;" -> BYTE;
            case "Ljava/lang/Short;" -> SHORT;
            case "Ljava/lang/Character;" -> CHAR;
            case "Ljava/lang/Integer;" -> INT;
            case "Ljava/lang/Long;" -> LONG;
            case "Ljava/lang/Float;" -> FLOAT;
            case "Ljava/lang/Double;" -> DOUBLE;
            case "Ljava/lang/Void;" -> VOID;
            default -> boxedDescriptor;
        };
    }

    public static ClassConstant classConstant(String nameOrDescriptor) {
        return new ClassConstant(internalName(nameOrDescriptor));
    }

    public static MethodTypeConstant methodType(String methodDescriptor) {
        return new MethodTypeConstant(Objects.requireNonNull(methodDescriptor, "methodDescriptor"));
    }

    public static MethodHandle staticHandle(String owner, String name, String descriptor) {
        return new MethodHandle(MethodHandle.Kind.INVOKE_STATIC, internalName(owner), name, descriptor, false);
    }

    public static MethodHandle staticHandle(String owner, String name, String descriptor, boolean isInterface) {
        return new MethodHandle(MethodHandle.Kind.INVOKE_STATIC, internalName(owner), name, descriptor, isInterface);
    }

    public static MethodHandle virtualHandle(String owner, String name, String descriptor) {
        return new MethodHandle(MethodHandle.Kind.INVOKE_VIRTUAL, internalName(owner), name, descriptor, false);
    }

    public static MethodHandle specialHandle(String owner, String name, String descriptor, boolean isInterface) {
        return new MethodHandle(MethodHandle.Kind.INVOKE_SPECIAL, internalName(owner), name, descriptor, isInterface);
    }

    public static MethodHandle interfaceHandle(String owner, String name, String descriptor) {
        return new MethodHandle(MethodHandle.Kind.INVOKE_INTERFACE, internalName(owner), name, descriptor, true);
    }

    public static MethodHandle constructorHandle(String owner, String descriptor) {
        return new MethodHandle(MethodHandle.Kind.NEW_INVOKE_SPECIAL, internalName(owner), INIT, descriptor, false);
    }

    /**
     * Index in the descriptor at which the logical parameter starts.
     */
    private static int parameterStart(String methodDescriptor, int logicalIndex) {
        int i = 1;
        int current = 0;
        int len = methodDescriptor.length();
        while (i < len && methodDescriptor.charAt(i) != ')') {
            if (current == logicalIndex) {
                return i;
            }
            i = advanceTypeEnd(methodDescriptor, i);
            current++;
        }
        throw new IndexOutOfBoundsException("Parameter index " + logicalIndex + " out of bounds for "
                        + methodDescriptor);
    }

    /**
     * Local variable slots taken by {@code this} and the parameters that start before {@code to}.
     */
    private static int slots(String methodDescriptor, boolean isStatic, int to) {
        int slot = isStatic ? 0 : 1;
        int i = 1;
        while (i < to && methodDescriptor.charAt(i) != ')') {
            int end = advanceTypeEnd(methodDescriptor, i);
            char c = methodDescriptor.charAt(i);
            slot += (end - i == 1 && (c == 'J' || c == 'D')) ? 2 : 1;
            i = end;
        }
        return slot;
    }

    private static boolean isPrimitiveChar(char c) {
        return c == 'V' || c == 'Z' || c == 'B' || c == 'C' || c == 'S' || c == 'I' || c == 'J' || c == 'F' || c == 'D';
    }

    private static int advanceTypeEnd(String descriptor, int start) {
        int i = start;
        int len = descriptor.length();
        while (i < len && descriptor.charAt(i) == '[') {
            i++;
        }
        if (i >= len) {
            throw new IllegalArgumentException("Truncated descriptor: " + descriptor);
        }
        if (descriptor.charAt(i) == 'L') {
            int semi = descriptor.indexOf(';', i + 1);
            if (semi < 0) {
                throw new IllegalArgumentException("Unterminated class descriptor: " + descriptor);
            }
            return semi + 1;
        }
        return i + 1;
    }

    /**
     * Secondary wrapper distinguishing a class constant ({@code LDC Foo.class}) from a plain {@code String} literal.
     */
    public record ClassConstant(String internalName) {

        public ClassConstant {
            internalName = Descriptor.internalName(internalName);
        }

    }

    /**
     * Secondary wrapper distinguishing a method-type constant ({@code LDC (I)V}) from a plain {@code String} literal.
     */
    public record MethodTypeConstant(String descriptor) {

        public MethodTypeConstant {
            Objects.requireNonNull(descriptor, "descriptor");
        }

    }

    /**
     * Backend-neutral representation of a JVM {@code CONSTANT_MethodHandle} entry.
     */
    public record MethodHandle(Kind kind, String owner, String name, String descriptor, boolean isInterface)
            implements Named {

        public MethodHandle {
            Objects.requireNonNull(kind, "kind");
            owner = Descriptor.internalName(owner);
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(descriptor, "descriptor");
        }

        public enum Kind {

            GET_FIELD(1),
            GET_STATIC(2),
            PUT_FIELD(3),
            PUT_STATIC(4),
            INVOKE_VIRTUAL(5),
            INVOKE_STATIC(6),
            INVOKE_SPECIAL(7),
            NEW_INVOKE_SPECIAL(8),
            INVOKE_INTERFACE(9);

            private final int tag;

            Kind(int tag) {
                this.tag = tag;
            }

            public static Kind fromTag(int tag) {
                return switch (tag) {
                    case 1 -> GET_FIELD;
                    case 2 -> GET_STATIC;
                    case 3 -> PUT_FIELD;
                    case 4 -> PUT_STATIC;
                    case 5 -> INVOKE_VIRTUAL;
                    case 6 -> INVOKE_STATIC;
                    case 7 -> INVOKE_SPECIAL;
                    case 8 -> NEW_INVOKE_SPECIAL;
                    case 9 -> INVOKE_INTERFACE;
                    default -> throw new IllegalArgumentException("Unknown method handle tag: " + tag);
                };
            }

            public int tag() {
                return tag;
            }

        }

    }

}
