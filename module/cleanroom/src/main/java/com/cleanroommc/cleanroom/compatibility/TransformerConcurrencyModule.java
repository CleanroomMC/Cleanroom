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
import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Makes coremod transformers safe to run on several class loading threads at once. Each fix covers state a transformer
 * shares across the classes it transforms.
 * <p>
 * EnderCore queues mixins from mod constructors, so its patch calls {@link GameLoader#mixinsQueued} for them.
 */
@Boot
@PatchModule(classes = {
                "codechicken/asm/ClassHierarchyManager",
                "com/bloodnbonesgaming/bnbgamingcore/core/util/ClassExtensionHelper",
                "hellfirepvp/astralsorcery/core/transform/AstralPatchTransformer",
                "com/zeitheron/hammercore/asm/HammerCoreTransformer", "vazkii/quark/base/asm/SafeClassWriter",
                TransformerConcurrencyModule.ENDER_CORE
        })
public final class TransformerConcurrencyModule extends CompatibilityTransformer {

    /**
     * Methods, by name and descriptor, that share state in fields, so they run one at a time. None of them may load a
     * game class, because the thread that load waits for may be waiting to enter the method. The game loader already
     * runs these transformers one at a time, unless one of them holds the others up for too long or is blocked on a
     * monitor another thread is in.
     */
    private static final Map<String, Set<String>> SYNCHRONIZED = Map.of(
            // A public HashMap of superclass caches, which only these two add to
            "codechicken/asm/ClassHierarchyManager",
            Set.of("declare(Ljava/lang/String;[B)V",
                    "getOrCreateCache(Ljava/lang/String;)Lcodechicken/asm/ClassHierarchyManager$SuperCache;"),
            // The superclasses of the last class asked about
            "com/bloodnbonesgaming/bnbgamingcore/core/util/ClassExtensionHelper",
            Set.of("doesClassExtend(Ljava/lang/String;Ljava/lang/String;[B)Z"),
            // The patch being applied
            "hellfirepvp/astralsorcery/core/transform/AstralPatchTransformer",
            Set.of("transformClassNode(Lorg/objectweb/asm/tree/ClassNode;Ljava/lang/String;Ljava/lang/String;)V"));
    /**
     * Classes whose static initializer builds a cache as a {@code HashMap} that every transform writes.
     */
    private static final Set<String> CONCURRENT_MAPS = Set.of("com/zeitheron/hammercore/asm/HammerCoreTransformer",
            "vazkii/quark/base/asm/SafeClassWriter");
    /**
     * Its {@code loadMixinSources} adds mixins, loads their classes, then loads their targets, in one {@code forEach}
     * each. The patcher needs each step done before it sees the classes of the next.
     */
    static final String ENDER_CORE = "com/enderio/core/common/transform/EnderCorePlugin";
    private static final String LOAD_MIXINS = Descriptor.method(Descriptor.VOID, Descriptor.STRING);
    private static final String LIST = "java/util/List";
    private static final String LAUNCH = "net/minecraft/launchwrapper/Launch";
    private static final String LAUNCH_LOADER = "net/minecraft/launchwrapper/LaunchClassLoader";
    private static final String GAME_LOADER = "com/cleanroommc/cleanroom/boot/GameLoader";
    private static final String HASH_MAP = "java/util/HashMap";
    private static final String CONCURRENT_HASH_MAP = "java/util/concurrent/ConcurrentHashMap";

    public TransformerConcurrencyModule() {
        super("cleanroom:transformer_concurrency", allTargets());
    }

    private static Set<String> allTargets() {
        Set<String> targets = new HashSet<>(SYNCHRONIZED.keySet());
        targets.addAll(CONCURRENT_MAPS);
        targets.add(ENDER_CORE);
        return targets;
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        Set<String> methods = SYNCHRONIZED.get(target.name());
        if (methods != null) {
            editor.methods(m -> methods.contains(m.name() + m.descriptor())).makeSynchronized();
            return;
        }
        if (ENDER_CORE.equals(target.name())) {
            editor.method("loadMixinSources", LOAD_MIXINS)
                    .on(InstructionMatch.callNamed(LIST, "forEach"))
                    .insertAfter(code -> code.getStatic(LAUNCH, "classLoader", LAUNCH_LOADER)
                            .checkCast(GAME_LOADER)
                            .invokeVirtual(GAME_LOADER, "mixinsQueued", Descriptor.VOID_METHOD));
            return;
        }
        editor.staticInitializer()
                .on(InstructionMatch.allocation(HASH_MAP))
                .replaceWith(code -> code.newObject(CONCURRENT_HASH_MAP))
                .on(InstructionMatch.callNamed(HASH_MAP, Descriptor.INIT))
                .replaceWith((insn, code) -> code.invokeConstructor(CONCURRENT_HASH_MAP,
                        Objects.requireNonNull(insn.memberDescriptor())));
    }

}
