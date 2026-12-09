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

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.CodeEmitter;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.util.Boot;
import com.cleanroommc.vectra.api.map.objs.Obj2BooleanMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import org.objectweb.asm.ClassReader;

import net.minecraft.launchwrapper.Launch;

import java.util.HashSet;
import java.util.Set;

/**
 * Answers TickCentral's {@code ClassSniffer.isInstanceOf} from the code index. TickCentral parses every supertype's
 * bytes on each class it transforms, and remembers only the classes that matched.
 * <p>
 * Its transformer list unwraps {@code ASMTransformerWrapper.TransformerWrapper} by reflecting on {@code parent}. Cleanroom
 * registers coremod transformers unwrapped, so the lookup is dropped and each read returns the transformer.
 */
@Boot
@PatchModule(classes = TickCentralModule.TARGET)
public final class TickCentralModule extends CompatibilityTransformer {

    static final String TARGET = "com/github/terminatornl/tickcentral/api/ClassSniffer";
    private static final String ORDERED_LIST = "com/github/terminatornl/tickcentral/asm/Compatibility$OrderedArrayList";
    // The compatibility step routes Field.get here before this transform runs
    private static final String MIXIN = "Lorg/spongepowered/asm/mixin/Mixin;";
    private static final String HOOKS = "com/cleanroommc/cleanroom/compatibility/TickCentralModule";
    private static final String IS_INSTANCE_OF = Descriptor.method(Descriptor.BOOLEAN, "org/objectweb/asm/ClassReader",
            Descriptor.STRING, Descriptor.BOOLEAN);
    private static final Obj2ObjMap<String, Obj2BooleanMap<String>> answers = Obj2ObjMap.concurrent();

    public TickCentralModule() {
        super("cleanroom:tickcentral", TARGET, ORDERED_LIST);
    }

    /**
     * @param obfuscated the supertype's stored name
     * @param noMixins   whether a {@code @Mixin} superclass ends the walk with false, as TickCentral does
     */
    public static boolean isInstanceOf(ClassReader reader, String obfuscated, boolean noMixins) {
        GameLoader loader = (GameLoader) Launch.classLoader;
        if (stored(loader, reader.getClassName()).equals(obfuscated)) {
            return true;
        }
        Obj2BooleanMap<String> known = answers.computeIfAbsent((noMixins ? "!" : "") + obfuscated,
                _ -> Obj2BooleanMap.concurrent());
        String superName = reader.getSuperName();
        if (superName != null) {
            String stored = stored(loader, superName);
            if (noMixins && Mixins.CLASSES.contains(stored)) {
                return false;
            }
            if (reaches(loader, known, stored, obfuscated, noMixins)) {
                return true;
            }
        }
        for (String iface : reader.getInterfaces()) {
            if (reaches(loader, known, stored(loader, iface), obfuscated, noMixins)) {
                return true;
            }
        }
        return false;
    }

    private static String stored(GameLoader loader, String internal) {
        return loader.untransformName(internal).replace('.', '/');
    }

    private static boolean reaches(GameLoader loader, Obj2BooleanMap<String> known, String stored, String obfuscated,
            boolean noMixins) {
        if (stored.equals(obfuscated)) {
            return true;
        }
        if (known.containsKey(stored)) {
            return known.get(stored);
        }
        boolean reaches = false;
        ClassInfo.Header header = loader.index().header(stored);
        // Mod classes name Minecraft's types by their MCP names
        String superName = header == null || header.superName() == null ? null : stored(loader, header.superName());
        if (header != null && !(noMixins && superName != null && Mixins.CLASSES.contains(superName))) {
            if (superName != null) {
                reaches = reaches(loader, known, superName, obfuscated, noMixins);
            }
            for (int i = 0; !reaches && i < header.interfaces().size(); i++) {
                reaches = reaches(loader, known, stored(loader, header.interfaces().get(i)), obfuscated, noMixins);
            }
        }
        known.put(stored, reaches);
        return reaches;
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        if (ORDERED_LIST.equals(target.name())) {
            editor.allMethods()
                    .on(InstructionMatch.callNamed("java/lang/Class", "getDeclaredField"))
                    .replaceWith(code -> code.pop2().pushNull())
                    .on(InstructionMatch.callNamed("java/lang/reflect/Field", "setAccessible"))
                    .replaceWith(CodeEmitter::pop2)
                    .on(InstructionMatch.callNamed("java/lang/reflect/Field", "get")
                                    .or(InstructionMatch.callNamed(COMPATIBILITY_HOOKS, "get")))
                    .replaceWith(code -> code.swap().pop());
            return;
        }
        editor.method("isInstanceOf", IS_INSTANCE_OF)
                .replaceBody(code -> code.aload(0)
                        .aload(1)
                        .iload(2)
                        .invokeStatic(HOOKS, "isInstanceOf", IS_INSTANCE_OF)
                        .ireturn());
    }

    private static final class Mixins {

        static final Set<String> CLASSES = new HashSet<>();

        static {
            for (SourceScan scan : ((GameLoader) Launch.classLoader).index().sources()) {
                CLASSES.addAll(scan.code().annotated(MIXIN));
            }
        }

    }

}
