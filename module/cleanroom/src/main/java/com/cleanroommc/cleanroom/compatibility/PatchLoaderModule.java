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
import com.cleanroommc.cleanroom.boot.transform.ByteTransformer;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.ImmutableListMultimap;
import com.google.common.collect.ListMultimap;
import com.google.common.hash.Hashing;
import org.apache.commons.compress.java.util.jar.Pack200;
import org.apache.commons.io.input.BoundedInputStream;

import net.minecraftforge.fml.common.patcher.ClassPatch;
import net.minecraftforge.fml.repackage.com.nothome.delta.GDiffPatcher;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.jar.JarOutputStream;

/**
 * GregicAdditionsCompatibility binary patches Gregic Additions through Forge's {@code ClassPatchManager}, which Cleanroom
 * does not have. Its setup hands the patches it reads to this class instead, and {@link #PATCHES} applies them.
 * It unpacks them with {@code java.util.jar.Pack200}, which the JDK removed, so it uses commons-compress' copy.
 */
@PatchModule(classes = PatchLoaderModule.TARGET)
public final class PatchLoaderModule extends CompatibilityTransformer implements PatchInstaller {

    static final String TARGET = "me/archen/patchloader/PatchLoaderSetup";

    public PatchLoaderModule() {
        super("cleanroom:patchloader",
                editor -> {
                    editor.method("injectData", INJECT_DATA)
                            .replaceBody(code -> code.loadThis()
                                    .invokeStatic(HOOKS, "collecting", Descriptor.method(LIST_MULTIMAP))
                                    .invokeSpecial(TARGET, "injectIntoPatchingManager", Descriptor.method(
                                                    Descriptor.VOID, LIST_MULTIMAP))
                                    .invokeStatic(HOOKS, "publish", Descriptor.VOID_METHOD)
                                    .returnVoid());
                    editor.methods(m -> !(m.name().equals("injectData") && m.descriptor().equals(INJECT_DATA)))
                            .on(InstructionMatch.callNamed(PACK200, "newUnpacker"))
                            .redirectToStatic(COMMONS_PACK200, "newUnpacker", Descriptor.method(COMMONS_UNPACKER))
                            .on(InstructionMatch.callOn(UNPACKER))
                            .replaceWith((insn, code) -> {
                                String type = Objects.requireNonNull(insn.memberDescriptor());
                                if ("unpack".equals(insn.memberName())
                                        && Descriptor.parameterCount(type) > 0
                                        && Descriptor.parameterType(type, 0).equals(Descriptor.type(INPUT_STREAM))) {
                                    code.invokeStatic(HOOKS, "unpack", Descriptor.prependParameter(type,
                                                    COMMONS_UNPACKER));
                                } else {
                                    code.invokeInterface(COMMONS_UNPACKER, Objects.requireNonNull(insn.memberName()),
                                            type);
                                }
                            });
                },
                TARGET);
    }

    private static final String PACK200 = "java/util/jar/Pack200";
    private static final String UNPACKER = "java/util/jar/Pack200$Unpacker";
    private static final String COMMONS_PACK200 = "org/apache/commons/compress/java/util/jar/Pack200";
    private static final String COMMONS_UNPACKER = "org/apache/commons/compress/java/util/jar/Pack200$Unpacker";
    private static final String HOOKS = "com/cleanroommc/cleanroom/compatibility/PatchLoaderModule";
    private static final String INPUT_STREAM = "java/io/InputStream";
    private static final String LIST_MULTIMAP = "com/google/common/collect/ListMultimap";
    private static final String INJECT_DATA = Descriptor.method(Descriptor.VOID, "java/util/Map");

    private static ListMultimap<String, ClassPatch> collecting = ArrayListMultimap.create();
    private static volatile ImmutableListMultimap<String, ClassPatch> patches = ImmutableListMultimap.of();

    /**
     * By source class name, as {@code ClassPatchManager} kept them.
     */
    public static ListMultimap<String, ClassPatch> collecting() {
        return collecting;
    }

    public static void unpack(Pack200.Unpacker unpacker, InputStream in, JarOutputStream out) throws IOException {
        // `commons-compress` reads a FilterInputStream's source directly, which skips the LZMA decoding around it
        unpacker.unpack(BoundedInputStream.builder().setInputStream(in).get(), out);
        // The JDK's unpacker finished the jar, and the setup reads it without closing
        out.finish();
    }

    public static void publish() {
        patches = ImmutableListMultimap.copyOf(collecting);
        collecting = ArrayListMultimap.create();
        CleanroomLog.compatibility().info("Loaded {} binary patches from GregicAdditionsCompatibility", patches.size());
    }

    /**
     * Runs on the stored bytes, before any other step, since each patch checks the class it was made against.
     */
    static final ByteTransformer PATCHES = new ByteTransformer() {

        @Override
        public String id() {
            return "cleanroom:patchloader";
        }

        @Override
        public boolean handles(ClassTarget target) {
            return (target.source() == null || !target.source().cleanroomMod())
                    && !patches.isEmpty()
                    && patches.containsKey(target.name().replace('/', '.'));
        }

        @Override
        public byte[] transform(String className, byte[] bytes) {
            for (ClassPatch patch : patches.get(className.replace('/', '.'))) {
                if (Hashing.adler32().hashBytes(bytes).asInt() != patch.inputChecksum) {
                    CleanroomLog.compatibility()
                            .error("Skipping the binary patch for {}, the class is not the one it was made against",
                                    patch.targetClassName);
                    continue;
                }
                try {
                    bytes = new GDiffPatcher().patch(bytes, patch.patch);
                } catch (IOException e) {
                    CleanroomLog.compatibility()
                            .error("Failed to apply the binary patch for {}", patch.targetClassName, e);
                }
            }
            return bytes;
        }

    };

    @Override
    public void install(GameLoader loader, Predicate<String> enabled) {
        loader.register(this);
        loader.register(PATCHES, ByteTransformer.Band.BEFORE_MIXIN, Integer.MIN_VALUE);
    }

}
