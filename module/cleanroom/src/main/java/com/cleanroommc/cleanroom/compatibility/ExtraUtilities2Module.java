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

import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.util.Boot;

/**
 * Extra Utilities 2's {@code FieldSetter} strips {@code Field.modifiers} and writes through {@code sun.reflect}
 * accessors, both gone. It keeps only the field, and writes go through {@link CompatibilityHooks#set}.
 */
@Boot
@PatchModule(classes = ExtraUtilities2Module.TARGET, config = "extraUtilities2")
public final class ExtraUtilities2Module extends CompatibilityTransformer {

    static final String TARGET = "com/rwtema/extrautils2/utils/datastructures/FieldSetter";
    private static final String SELF = TARGET;
    private static final String FIELD = "java/lang/reflect/Field";
    private static final String REFLECTION_HELPER = "net/minecraftforge/fml/relauncher/ReflectionHelper";
    private static final String FIND_FIELD = Descriptor.method(FIELD, Descriptor.CLASS, "[Ljava/lang/String;");
    private static final String SET = Descriptor.method(Descriptor.VOID, FIELD, Descriptor.OBJECT, Descriptor.OBJECT);

    public ExtraUtilities2Module() {
        super("cleanroom:extrautils2",
                editor -> {
                    editor.staticInitializer().returnVoid();
                    editor.constructors()
                            .replaceBody(code -> code.aload(0)
                                    .invokeConstructor(Descriptor.OBJECT, Descriptor.VOID_METHOD)
                                    .aload(0)
                                    .aload(1)
                                    .aload(2)
                                    .invokeStatic(REFLECTION_HELPER, "findField", FIND_FIELD)
                                    .putField(SELF, "field", FIELD)
                                    .returnVoid());
                    editor.methodsNamed("apply")
                            .replaceBody(code -> code.aload(0)
                                    .getField(SELF, "field", FIELD)
                                    .aload(1)
                                    .aload(2)
                                    .invokeStatic(COMPATIBILITY_HOOKS, "set", SET)
                                    .returnVoid());
                },
                TARGET);
    }

}
