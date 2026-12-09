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
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.transform.Op;
import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPoolFilter;
import com.cleanroommc.cleanroom.boot.util.Boot;
import com.cleanroommc.cleanroom.boot.util.RawClassReader;

import org.jspecify.annotations.Nullable;

import net.minecraft.launchwrapper.Launch;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Gives coremod transformers that parse every class a cheap check first, so each only parses the classes it changes.
 */
@Boot
@PatchModule(classes = { CoremodScanModule.MICDOODLE, CoremodScanModule.LAGGOGGLES, CoremodScanModule.INVTWEAKS })
public final class CoremodScanModule extends CompatibilityTransformer {

    static final String MICDOODLE = "micdoodle8/mods/miccore/MicdoodleTransformer";
    static final String LAGGOGGLES = "com/github/terminatornl/laggoggles/tickcentral/RenderManagerTransformer";
    static final String INVTWEAKS = "invtweaks/forge/asm/ContainerTransformer";
    private static final String INT_CACHE = "net/minecraft/world/gen/layer/IntCache";
    private static final List<String> RENDER_MANAGER = List.of("net.minecraft.client.renderer.entity.RenderManager",
            "com.github.terminatornl.laggoggles.tickcentral.RenderManagerAdapter");
    private static final List<String> CONTAINER_ANNOTATIONS = List.of("Linvtweaks/api/container/ChestContainer;",
            "Linvtweaks/api/container/InventoryContainer;", "Linvtweaks/api/container/IgnoreContainer;");
    private static final String HOOKS = "com/cleanroommc/cleanroom/compatibility/CoremodScanModule";
    private static final String CLASS_READER = "org/objectweb/asm/ClassReader";
    private static final String TRANSFORM = Descriptor.method("[B", Descriptor.STRING, Descriptor.STRING, "[B");
    private static final String BYTES_CHECK = Descriptor.method(Descriptor.BOOLEAN, "[B");
    private static final String NAME_CHECK = Descriptor.method(Descriptor.BOOLEAN, Descriptor.STRING);

    public CoremodScanModule() {
        super("cleanroom:coremod_scans", MICDOODLE, LAGGOGGLES, INVTWEAKS);
    }

    /**
     * Whether a class calls {@code IntCache}, the only thing Galacticraft's {@code transformRefs} changes.
     */
    public static boolean callsIntCache(byte[] bytes) {
        // The filter matches a readable pool without the name, so an unreadable class counts as calling
        try (var pool = RawClassReader.sharedPool()) {
            return !IntCache.absent().matches(pool, bytes);
        }
    }

    public static boolean rendersEntities(String transformedName) {
        return RENDER_MANAGER.contains(transformedName);
    }

    /**
     * Whether InvTweaks' annotation pass can find one of its container annotations on the class.
     */
    public static boolean marksContainer(String transformedName) {
        return Containers.MARKED.contains(transformedName.replace('.', '/'));
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        switch (target.name()) {
            case MICDOODLE ->
                    editor.methodsNamed("transformRefs")
                            .guardEntry(code -> code.aload(1).invokeStatic(HOOKS, "callsIntCache", BYTES_CHECK),
                                    Op.IFNE, skip -> skip.aload(1).areturn());
            case LAGGOGGLES ->
                    editor.method("transform", TRANSFORM)
                            .guardEntry(code -> code.aload(2).invokeStatic(HOOKS, "rendersEntities", NAME_CHECK),
                                    Op.IFNE, skip -> skip.aload(3).areturn());
            // The check goes before InvTweaks parses the class, after its checks by name
            case INVTWEAKS ->
                    editor.method("transform", TRANSFORM)
                            .on(InstructionMatch.allocation(CLASS_READER))
                            .first()
                            .insertBefore(code -> code.aload(2)
                                    .invokeStatic(HOOKS, "marksContainer", NAME_CHECK)
                                    .ifThen(Op.IFEQ, skip -> skip.aload(3).areturn()));
            default -> { }
        }
    }

    private static final class IntCache {

        private static volatile @Nullable CompiledPoolFilter absent;

        static CompiledPoolFilter absent() {
            CompiledPoolFilter resolved = absent;
            if (resolved != null) {
                return resolved;
            }
            String obfuscated = ((GameLoader) Launch.classLoader).untransformName(INT_CACHE).replace('.', '/');
            resolved = CompiledPoolFilter.not(CompiledPoolFilter.utf8Any(new String[] { INT_CACHE, obfuscated }));
            if (!obfuscated.equals(INT_CACHE)) {
                absent = resolved;
            }
            return resolved;
        }

    }

    private static final class Containers {

        static final Set<String> MARKED = new HashSet<>();

        static {
            for (SourceScan scan : ((GameLoader) Launch.classLoader).index().sources()) {
                for (String annotation : CONTAINER_ANNOTATIONS) {
                    MARKED.addAll(scan.code().annotated(annotation));
                }
            }
        }

    }

}
