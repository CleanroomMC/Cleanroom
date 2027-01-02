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
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.transform.Op;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.List;
import java.util.Set;

/**
 * Aroma1997Core, Up And Down And All Around and Fermion Lib map srg names to mcp names by name alone, from tables they
 * copy out of {@code FMLDeobfuscatingRemapper}'s {@code rawFieldMaps} and {@code rawMethodMaps}, which Cleanroom's
 * remapper doesn't keep. Their lookups ask {@code FMLDeobfuscatingRemapper.mapMemberName} instead, and the copies are
 * skipped. Aroma1997Core and Up And Down only copy in a dev environment. Fermion Lib also tries in production and logs
 * the failure as an error.
 */
@Boot
@PatchModule(classes = {
                "aroma1997/core/coremod/MCPNames",
                "uk/co/mysterymayhem/gravitymod/asm/util/obfuscation/ObfuscationHelper",
                "uk/co/mysterymayhem/gravitymod/asm/util/obfuscation/names/DeobfAwareString",
                "net/thesilkminer/mc/fermion/asm/api/MappingUtilities"
        })
public final class MemberNameModule extends CompatibilityTransformer {

    public static final List<String> TARGETS = List.of("aroma1997/core/coremod/MCPNames",
            "uk/co/mysterymayhem/gravitymod/asm/util/obfuscation/ObfuscationHelper",
            "uk/co/mysterymayhem/gravitymod/asm/util/obfuscation/names/DeobfAwareString",
            "net/thesilkminer/mc/fermion/asm/api/MappingUtilities");
    private static final String REMAPPER = "net/minecraftforge/fml/common/asm/transformers/deobf/FMLDeobfuscatingRemapper";
    private static final String LOOKUP = Descriptor.method(Descriptor.STRING, Descriptor.STRING);

    public MemberNameModule() {
        super("cleanroom:member_name", TARGETS);
    }

    /**
     * Replaces each named {@code String -> String} method with a lookup of the argument in {@code slot}.
     */
    private static void lookups(ClassEditor editor, int slot, String... names) {
        Set<String> targets = Set.of(names);
        editor.methods(m -> targets.contains(m.name()) && m.descriptor().equals(LOOKUP))
                .replaceBody(code -> code.getStatic(REMAPPER, "INSTANCE", REMAPPER)
                        .aload(slot)
                        .invokeVirtual(REMAPPER, "mapMemberName", LOOKUP)
                        .areturn());
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        switch (target.name()) {
            case "aroma1997/core/coremod/MCPNames" -> {
                lookups(editor, 0, "field", "method");
                editor.staticInitializer().on(InstructionMatch.callNamed("mcp")).replaceWithInt(0);
            }
            case "uk/co/mysterymayhem/gravitymod/asm/util/obfuscation/ObfuscationHelper" ->
                    editor.staticInitializer()
                            .on(InstructionMatch.fieldReadNamed("IS_DEV_ENVIRONMENT")
                                            .and(InstructionMatch.opcode(Op.GETSTATIC)))
                            .replaceWithInt(0);
            case "uk/co/mysterymayhem/gravitymod/asm/util/obfuscation/names/DeobfAwareString" ->
                    lookups(editor, 1, "getDeobfName");
            // Fermion logs the missing raw maps as a serious error, which no longer applies
            default -> {
                lookups(editor, 1, "mapMethod", "mapField");
                editor.constructors().on(InstructionMatch.callNamed("e")).replaceWith(code -> code.pop2().pop());
            }
        }
    }

}
