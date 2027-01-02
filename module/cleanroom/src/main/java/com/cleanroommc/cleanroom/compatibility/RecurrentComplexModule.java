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

import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.CodeEmitter;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.util.Boot;

/**
 * Recurrent Complex trips on three things Cleanroom changed:
 * <ul>
 * <li>{@code NBTToJson.getNBTTypeSmart} guesses types from how Gson parsed numbers, which newer Gson parses lazily</li>
 * <li>{@code Parameters.index} reads {@code StringReader.next}, which Java 24 moved into the wrapped reader</li>
 * <li>{@code WorldgenMonitor.create} adds an appender to a log4j core logger, which breaks Cleanroom's logging</li>
 * </ul>
 */
@Boot
@PatchModule(classes = {
                RecurrentComplexModule.NBT_TO_JSON, RecurrentComplexModule.PARAMETERS,
                RecurrentComplexModule.WORLDGEN_MONITOR
        },
        config = "recurrentComplex")
public final class RecurrentComplexModule extends CompatibilityTransformer {

    static final String NBT_TO_JSON = "ivorius/reccomplex/json/NBTToJson";
    static final String PARAMETERS = "ivorius/reccomplex/shadow/mcopts/commands/parameters/Parameters";
    static final String WORLDGEN_MONITOR = "ivorius/reccomplex/world/gen/feature/WorldgenMonitor";

    public RecurrentComplexModule() {
        super("cleanroom:reccomplex", NBT_TO_JSON, PARAMETERS, WORLDGEN_MONITOR);
    }

    /**
     * The static method {@code name} returns {@code ModHooks.hook(arg)}.
     */
    private static void delegate(ClassEditor editor, String name, String hook, String type) {
        editor.method(name, type).delegateToStatic(MOD_HOOKS, hook, type);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        switch (target.name()) {
            case NBT_TO_JSON ->
                    delegate(editor, "getNBTTypeSmart", "nbtType", Descriptor.method(Descriptor.CLASS,
                                    "com/google/gson/JsonElement"));
            case PARAMETERS ->
                    delegate(editor, "index", "index", Descriptor.method(Descriptor.INT, "java/io/StringReader"));
            default ->
                    editor.methodsNamed("create")
                            .on(InstructionMatch.callNamed("org/apache/logging/log4j/core/Logger", "addAppender"))
                            .replaceWith(CodeEmitter::pop2);
        }
    }

}
