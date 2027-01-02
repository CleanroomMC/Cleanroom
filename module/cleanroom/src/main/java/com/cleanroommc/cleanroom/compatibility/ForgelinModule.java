/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility;

import com.cleanroommc.cleanroom.boot.transform.Access;
import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.transform.LabelRef;
import com.cleanroommc.cleanroom.boot.transform.Op;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.List;

/**
 * Forgelin-Continuous's {@code kotlin-reflect} resolves the Java method of every inherited member while it computes a
 * class's fake overrides. Reobfuscation renamed Kotlin overrides of Minecraft methods, such as {@code update} to
 * {@code func_73660_a}, but their Kotlin metadata keeps the old name, so that lookup throws and the class can't be
 * reflected at all. A member whose method can't be found now takes its Java parameter types from the erasure of its
 * Kotlin ones. It then stays apart from the Minecraft method it overrides, as two members.
 * <p>
 * Kotlin 1.3 compiled {@code UByteArray.get} as {@code get-impl}. Forgelin-Continuous no longer adds it back, so
 * {@code UByteArray} gets it here.
 */
@Boot
@PatchModule(classes = "kotlin/reflect/jvm/internal/FakeOverridesKt", config = "forgelinContinuous")
public final class ForgelinModule extends CompatibilityTransformer {

    private static final String FAKE_OVERRIDES = "kotlin/reflect/jvm/internal/FakeOverridesKt";
    private static final String CALLABLE_SIGNATURE = "kotlin/reflect/jvm/internal/EquatableCallableSignature";
    private static final String U_BYTE_ARRAY = "kotlin/UByteArray";
    public static final List<String> TARGETS = List.of(FAKE_OVERRIDES, CALLABLE_SIGNATURE, U_BYTE_ARRAY);
    private static final String INTERNAL_ERROR = "kotlin/reflect/jvm/internal/KotlinReflectionInternalError";
    private static final String K_TYPE = "kotlin/reflect/KType";
    private static final String K_CLASS = "kotlin/reflect/KClass";
    private static final String LIST = "java/util/List";
    private static final String ITERATOR = "java/util/Iterator";
    private static final String ARRAY_LIST = "java/util/ArrayList";
    private static final String SIGNATURE_KIND = "kotlin/reflect/jvm/internal/SignatureKind";
    private static final String K_TYPES_JVM = "kotlin/reflect/jvm/KTypesJvm";
    private static final String CLASS_MAPPING = "kotlin/jvm/JvmClassMappingKt";
    private static final int KOTLIN_TYPES = 5;
    private static final int JAVA_TYPES = 6;
    private static final int GENERIC_TYPES = 7;

    public ForgelinModule() {
        super("cleanroom:forgelin", TARGETS);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        switch (target.name()) {
            case FAKE_OVERRIDES ->
                    editor.methodsNamed("toEquatableCallableSignature")
                            .on(InstructionMatch.callNamed("getJavaMethod"))
                            .replaceWith((invoke, code) -> {
                                int fn = code.allocateObjectLocal();
                                int found = code.allocateObjectLocal();
                                code.astore(fn)
                                        .pushNull()
                                        .astore(found)
                                        .tryCatch(INTERNAL_ERROR,
                                                attempt -> attempt.aload(fn).emitOriginal(invoke).astore(found),
                                                handler -> handler.pop())
                                        .aload(found);
                            });
            case CALLABLE_SIGNATURE -> {
                String size = Descriptor.method(Descriptor.INT);
                String add = Descriptor.method(Descriptor.BOOLEAN, Descriptor.OBJECT);
                editor.constructors().atEntry(code -> {
                    LabelRef body = code.newLabel();
                    LabelRef next = code.newLabel();
                    LabelRef erasedAll = code.newLabel();
                    int erased = code.allocateObjectLocal();
                    int types = code.allocateObjectLocal();
                    code.aload(1)
                            .getStatic(SIGNATURE_KIND, "FUNCTION", SIGNATURE_KIND)
                            .jump(Op.IF_ACMPNE, body)
                            .aload(JAVA_TYPES)
                            .invokeInterface(LIST, "size", size)
                            .aload(KOTLIN_TYPES)
                            .invokeInterface(LIST, "size", size)
                            .jump(Op.IF_ICMPEQ, body)
                            .newObject(ARRAY_LIST)
                            .dup()
                            .invokeConstructor(ARRAY_LIST, Descriptor.VOID_METHOD)
                            .astore(erased)
                            .aload(KOTLIN_TYPES)
                            .invokeInterface(LIST, "iterator", Descriptor.method(ITERATOR))
                            .astore(types)
                            .bind(next)
                            .aload(types)
                            .invokeInterface(ITERATOR, "hasNext", Descriptor.method(Descriptor.BOOLEAN))
                            .ifEq(erasedAll)
                            .aload(erased)
                            .aload(types)
                            .invokeInterface(ITERATOR, "next", Descriptor.method(Descriptor.OBJECT))
                            .checkCast(K_TYPE)
                            .invokeStatic(K_TYPES_JVM, "getJvmErasure", Descriptor.method(K_CLASS, K_TYPE))
                            .invokeStatic(CLASS_MAPPING, "getJavaClass", Descriptor.method(Descriptor.CLASS, K_CLASS))
                            .invokeInterface(LIST, "add", add)
                            .pop()
                            .gotoLabel(next)
                            .bind(erasedAll)
                            .aload(erased)
                            .astore(JAVA_TYPES)
                            .aload(erased)
                            .astore(GENERIC_TYPES)
                            .bind(body);
                });
            }
            default -> {
                String get = Descriptor.method(Descriptor.BYTE, "[B", Descriptor.INT);
                editor.addMethod("get-impl", get, Access.PUBLIC | Access.STATIC | Access.FINAL,
                        code -> code.aload(0).iload(1).invokeStatic(U_BYTE_ARRAY, "get-w2LRezQ", get).ireturn());
            }
        }
    }

}
