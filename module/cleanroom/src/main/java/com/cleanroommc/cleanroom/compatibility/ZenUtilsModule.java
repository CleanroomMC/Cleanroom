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
import com.cleanroommc.cleanroom.boot.bedrock.Source;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.CodeCursor;
import com.cleanroommc.cleanroom.boot.transform.CodeEmitter;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.transform.InstructionView;
import com.cleanroommc.cleanroom.boot.transform.Op;
import com.cleanroommc.cleanroom.boot.util.Boot;

import net.minecraft.launchwrapper.Launch;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Boot
@PatchModule(classes = ZenUtilsModule.TARGET)
public final class ZenUtilsModule extends CompatibilityTransformer {

    static final String TARGET = "youyihj/zenutils/impl/util/InternalUtils";
    private static final String BYTES_PROVIDER = "youyihj/zenutils/impl/util/LaunchClassLoaderBytesProvider";
    private static final String MINECRAFT_BYTES = "youyihj/zenutils/impl/util/DeobfMinecraftBytesProvider";
    private static final String ZEN_MIXIN = "youyihj/zenutils/impl/zenscript/mixin/ZenMixin";
    private static final String TCON_TRAIT = "com/teamacronymcoders/contenttweaker/modules/tinkers/traits/TConTraitRepresentation";
    private static final String CONARM_TRAIT = "c4/conarm/integrations/contenttweaker/traits/ConArmTraitRepresentation";
    private static final String EVENT_MANAGER = "youyihj/zenutils/impl/event/GenericEventManagerImpl";
    private static final Set<String> EVENT_LOOKUPS = Set.of("getListenerList", "registerCTEventHandler",
            "registerNativeEventHandler");
    private static final String HOOKS = "com/cleanroommc/cleanroom/compatibility/ZenUtilsModule";
    private static final String EXCLUDED = "youyihj/zenutils/impl/member/bytecode/ClassExcludedException";
    private static final String MAP = "java/util/Map";
    private static final String EVENT_BUS = "net/minecraftforge/fml/common/eventhandler/EventBus";
    private static final String LISTENER_LIST = Descriptor.method(
            "net/minecraftforge/fml/common/eventhandler/ListenerList", Descriptor.CLASS);
    private static final String CLASS_PATH = Descriptor.method("java/util/List");
    private static final String FOUNDATION = "top.outlands.foundation.boot.ActualClassLoader";
    private static final InstructionMatch CLEANROOM_FLAG = InstructionMatch.staticFieldRead(
            "youyihj/zenutils/Reference", "IS_CLEANROOM", "Z");
    // Patched only in builds of Zen Utils that name Foundation's loader
    private static final Set<String> FOUNDATION_TARGETS = Set.of(TARGET, BYTES_PROVIDER, ZEN_MIXIN);
    private static final String BYTES = Descriptor.method("[B", Descriptor.STRING);

    public ZenUtilsModule() {
        super("cleanroom:zenutils", TARGET, BYTES_PROVIDER, MINECRAFT_BYTES, ZEN_MIXIN, TCON_TRAIT, CONARM_TRAIT,
                EVENT_MANAGER);
    }

    public static boolean isClassName(String name) {
        return name.contains(".") && !name.endsWith("-info");
    }

    public static byte[] classBytes(String name) throws ClassNotFoundException {
        // ZenUtils defines a class again from its bytes, which the JVM refuses for java classes
        // Without the bytes it uses reflection
        if (name.startsWith("java.")) {
            throw new ClassNotFoundException(name);
        }
        GameLoader loader = (GameLoader) Launch.classLoader;
        try {
            String stored = loader.untransformName(name);
            byte[] bytes = loader.getAnyClassBytes(stored);
            if (bytes != null) {
                return loader.isExcluded(name) || loader.isClassLoaderExcluded(name)
                        ? bytes
                        : loader.runTransformers(stored, loader.transformName(name), bytes);
            }
        } catch (IOException | LinkageError e) {
            throw new ClassNotFoundException(name, e);
        }
        throw new ClassNotFoundException(name);
    }

    public static void registerScriptClasses(Map<String, byte[]> classes) {
        ((GameLoader) Launch.classLoader).registerGeneratedClasses(classes);
    }

    public static List<Path> minecraftClassPath() {
        return ((GameLoader) Launch.classLoader)
                .index()
                .sources()
                .stream()
                .map(SourceScan::source)
                .filter(source -> source.origin() == Source.Origin.GAME)
                .flatMap(source -> source.paths().stream())
                .toList();
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        if (FOUNDATION_TARGETS.contains(target.name()) && !editor.view().constantPool().containsString(FOUNDATION)) {
            return;
        }
        switch (target.name()) {
            case TARGET ->
                    // CleanMix's class tracker already queries the game loader on ZenUtils' Mixin path
                    editor.methodsNamed(Descriptor.CLINIT, "isClassLoadedOnLCL").on(CLEANROOM_FLAG).replaceWithInt(0);
            case BYTES_PROVIDER -> {
                editor.staticInitializer().returnVoid();
                editor.method("getClassBytes", BYTES)
                        .replaceBody(code -> code.aload(1)
                                .invokeStatic(HOOKS, "isClassName", Descriptor.method(Descriptor.BOOLEAN,
                                                Descriptor.STRING))
                                .ifThen(Op.IFEQ,
                                        excluded -> excluded.newObject(EXCLUDED)
                                                .dup()
                                                .aload(1)
                                                .invokeConstructor(EXCLUDED, Descriptor.method(Descriptor.VOID,
                                                                Descriptor.STRING))
                                                .athrow())
                                .aload(1)
                                .invokeStatic(HOOKS, "classBytes", BYTES)
                                .areturn());
            }
            case MINECRAFT_BYTES -> {
                if (!editor.view().constantPool().containsString("java.class.path")) {
                    return;
                }
                editor.method("getClassPath", CLASS_PATH)
                        .replaceBody(code -> code.invokeStatic(HOOKS, "minecraftClassPath", CLASS_PATH).areturn());
            }
            case ZEN_MIXIN -> editor.method("load", Descriptor.VOID_METHOD).code(MixinScriptClasses::new);
            // ZenUtils writes setters with a max stack of 0, which LaunchWrapper's deobfuscation pass recomputed
            case TCON_TRAIT, CONARM_TRAIT -> editor.allMethods().recomputeMaxs();
            case EVENT_MANAGER -> editor.methods(m -> EVENT_LOOKUPS.contains(m.name())).code(EventListenerLists::new);
            default -> { }
        }
    }

    /**
     * Zen Utils constructs an event only to call getListenerList on it, which needs the no-arg constructor Forge used to
     * inject. The construction and the call become one {@code EventBus.listenerList} lookup.
     */
    private static final class EventListenerLists implements CodeCursor {

        private boolean replaced;
        private boolean constructed;

        @Override
        public void accept(InstructionView insn, CodeEmitter code) {
            if (constructed) {
                constructed = false;
                if (insn.op() == Op.CHECKCAST) {
                    return;
                }
            }
            if (insn.isInvoke() && "java/lang/Class".equals(insn.owner()) && "newInstance".equals(insn.memberName())) {
                code.invokeStatic(EVENT_BUS, "listenerList", LISTENER_LIST);
                replaced = constructed = true;
            } else if (!(replaced
                    && insn.isInvoke()
                    && "getListenerList".equals(insn.memberName())
                    && "net/minecraftforge/fml/common/eventhandler/Event".equals(insn.owner()))) {
                code.emitOriginal(insn);
            }
        }

    }

    private static final class MixinScriptClasses implements CodeCursor {

        private boolean readingCache;
        private boolean writingCache;
        private int lastLoad;

        @Override
        public void accept(InstructionView insn, CodeEmitter code) {
            if (CLEANROOM_FLAG.test(insn)) {
                readingCache = true;
            }
            if (insn.isInvoke()) {
                String owner = insn.owner();
                String name = insn.memberName();
                if (readingCache && "zone/rong/mixinbooter/util/Environment".equals(owner) && "side".equals(name)) {
                    code.aload(0);
                    readingCache = false;
                } else if ("java/util/Map".equals(owner) && "forEach".equals(name)) {
                    // ZenUtils has finished collecting the script classes when forEach returns
                    code.emitOriginal(insn);
                    writingCache = true;
                    return;
                } else if (writingCache
                        && "com/google/common/collect/ImmutableMap$Builder".equals(owner)
                        && "build".equals(name)) {
                    code.aload(lastLoad).emitOriginal(insn);
                } else if (writingCache
                        && "youyihj/zenutils/impl/zenscript/mixin/ZenMainSchedule".equals(owner)
                        && "onMixinLoaded".equals(name)) {
                    code.invokeStatic(HOOKS, "registerScriptClasses", Descriptor.method(Descriptor.VOID, MAP));
                    writingCache = false;
                }
            } else if (writingCache && insn.isLoad()) {
                lastLoad = insn.varSlot();
            }
            if (readingCache || writingCache) {
                code.nop();
            } else {
                code.emitOriginal(insn);
            }
        }

    }

}
