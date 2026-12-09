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
import com.cleanroommc.cleanroom.boot.transform.CodeCursor;
import com.cleanroommc.cleanroom.boot.transform.CodeEmitter;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionView;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.Set;

/**
 * {@code kpan}'s coremods find their own transformer by reflecting on {@code ASMTransformerWrapper.TransformerWrapper}'s
 * {@code parent}. Cleanroom registers coremod transformers unwrapped, so that read returns the transformer.
 * <p>
 * The name remappers also reflect on {@code FMLDeobfuscatingRemapper}'s {@code classLoader}, which Cleanroom's remapper lacks,
 * so they get {@code Launch.classLoader}. Their coremods reorder the loader's {@code transformers} to run after
 * deobfuscation, which Cleanroom already does, so they reorder a copy.
 * <p>
 * Each {@code MyAsmNameRemapper} copies {@code FMLDeobfuscatingRemapper}'s {@code rawFieldMaps} and
 * {@code rawMethodMaps}, which Cleanroom's remapper doesn't keep. Its four lookups ask the remapper instead, and the
 * copy is skipped.
 */
@Boot
@PatchModule(classes = {
                "kpan/better_fc/asm/core/ASMTransformer", "kpan/better_fc/asm/hook/HK_Loader",
                "kpan/b_water_mesh/asm/core/AsmTransformer", "kpan/heavy_fallings/asm/core/AsmTransformer",
                "kpan/srg2mcp_name_remapper/Remapper", "kpan/better_fc/asm/core/MyAsmNameRemapper",
                "kpan/b_line_break/asm/core/MyAsmNameRemapper", "kpan/bq_popup/asm/core/MyAsmNameRemapper",
                "kpan/ig_custom_stuff/asm/core/MyAsmNameRemapper", "kpan/nutrition_gtceu/asm/core/MyAsmNameRemapper",
                "kpan/p455w0rdwt_patch/asm/core/MyAsmNameRemapper", "kpan/uti_alsofluids/asm/core/MyAsmNameRemapper"
        })
public final class KpanModule extends CompatibilityTransformer {

    public static final Set<String> TARGETS = Set.of("kpan/better_fc/asm/core/ASMTransformer",
            "kpan/better_fc/asm/hook/HK_Loader", "kpan/b_water_mesh/asm/core/AsmTransformer",
            "kpan/heavy_fallings/asm/core/AsmTransformer", "kpan/srg2mcp_name_remapper/Remapper",
            "kpan/better_fc/asm/core/MyAsmNameRemapper", "kpan/b_line_break/asm/core/MyAsmNameRemapper",
            "kpan/bq_popup/asm/core/MyAsmNameRemapper", "kpan/ig_custom_stuff/asm/core/MyAsmNameRemapper",
            "kpan/nutrition_gtceu/asm/core/MyAsmNameRemapper", "kpan/p455w0rdwt_patch/asm/core/MyAsmNameRemapper",
            "kpan/uti_alsofluids/asm/core/MyAsmNameRemapper");
    private static final String LAUNCH_CLASS_LOADER = "net/minecraft/launchwrapper/LaunchClassLoader";
    private static final String LAUNCH = "net/minecraft/launchwrapper/Launch";
    private static final String ARRAY_LIST = "java/util/ArrayList";
    private static final String COLLECTION_INIT = Descriptor.method(Descriptor.VOID, "java/util/Collection");
    private static final String REMAPPER = "net/minecraftforge/fml/common/asm/transformers/deobf/FMLDeobfuscatingRemapper";
    private static final String MEMBER = Descriptor.method(Descriptor.STRING, Descriptor.STRING, Descriptor.STRING,
            Descriptor.STRING);
    private static final String FIELD = Descriptor.method(Descriptor.STRING, Descriptor.STRING, Descriptor.STRING);
    private static final String OBF_NAME = Descriptor.method(Descriptor.STRING, Descriptor.STRING, Descriptor.STRING,
            Descriptor.BOOLEAN);

    public KpanModule() {
        super("cleanroom:kpan", TARGETS);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        editor.allMethods().code(Unwrap::new);
        if (target.name().endsWith("/AsmTransformer")) {
            // `rearrange()` moves the transformer after FML's deobfuscation one, which never runs here
            // It finds itself instead and throws when it is the last transformer
            editor.method("rearrange", Descriptor.VOID_METHOD).returnVoid();
        }
        if (!target.name().endsWith("/MyAsmNameRemapper")) {
            return;
        }
        editor.method("loadDeobfMap", Descriptor.VOID_METHOD).returnVoid();
        editor.method("obf2SrgMethodName", MEMBER)
                .replaceBody(code -> code
                        .getStatic(REMAPPER, "INSTANCE", REMAPPER)
                        .aload(0)
                        .aload(1)
                        .aload(2)
                        .invokeVirtual(REMAPPER, "mapMethodName", MEMBER)
                        .areturn());
        editor.method("obf2SrgFieldName", FIELD)
                .replaceBody(code -> code
                        .getStatic(REMAPPER, "INSTANCE", REMAPPER)
                        .aload(0)
                        .aload(1)
                        .pushNull()
                        .invokeVirtual(REMAPPER, "mapFieldName", MEMBER)
                        .areturn());
        editor.method("srg2ObfMethodName", MEMBER)
                .replaceBody(code -> code
                        .aload(0)
                        .aload(1)
                        .pushBoolean(true)
                        .invokeStatic(COMPATIBILITY_HOOKS, "obfuscatedMemberName", OBF_NAME)
                        .areturn());
        editor.method("srg2ObfFieldName", FIELD)
                .replaceBody(code -> code
                        .aload(0)
                        .aload(1)
                        .pushBoolean(false)
                        .invokeStatic(COMPATIBILITY_HOOKS, "obfuscatedMemberName", OBF_NAME)
                        .areturn());
    }

    private static final class Unwrap implements CodeCursor {

        private Object lastConstant;

        @Override
        public void accept(InstructionView insn, CodeEmitter code) {
            Object prev = lastConstant;
            lastConstant = insn.isConstant() ? insn.constantValue() : null;
            if (insn.isInvoke() && "getPrivateField".equals(insn.memberName())) {
                // `getPrivateField(TransformerWrapper.class, transformer, "parent")` becomes the transformer
                if ("parent".equals(prev)) {
                    code.pop().swap().pop();
                    return;
                }
                // `getPrivateField(FMLDeobfuscatingRemapper.INSTANCE, "classLoader")` becomes `Launch.classLoader`
                if ("classLoader".equals(prev)) {
                    code.pop2().getStatic(LAUNCH, "classLoader", LAUNCH_CLASS_LOADER);
                    return;
                }
                // `getPrivateField(loader, "transformers")` becomes a copy of `loader.getTransformers()`
                if ("transformers".equals(prev)) {
                    code.pop()
                            .checkCast(LAUNCH_CLASS_LOADER)
                            .invokeVirtual(LAUNCH_CLASS_LOADER, "getTransformers", Descriptor.method("java/util/List"))
                            .newObject(ARRAY_LIST)
                            .dupX1()
                            .swap()
                            .invokeConstructor(ARRAY_LIST, COLLECTION_INIT);
                    return;
                }
            }
            code.emitOriginal(insn);
        }

    }

}
