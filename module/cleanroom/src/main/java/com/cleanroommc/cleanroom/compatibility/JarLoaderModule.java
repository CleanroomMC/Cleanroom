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

/**
 * Mods that extract jars at launch and add them to {@code LaunchClassLoader}. Bedrock indexes those jars during its
 * scan, so the extraction and loading steps are dropped:
 * <ul>
 * <li>TickProfiler's {@code LibLoader.init} downloads and adds its libraries.</li>
 * <li>fixRTM's {@code JarInJarModLoader.load} decompresses its core jar and loads its coremods a second time.</li>
 * <li>jsMacros' {@code JsMacrosEarlyRiser.loadManifestDeps} extracts its {@code JsMacrosDeps}.</li>
 * <li>ForgeEssentials' {@code FELaunchHandler} extracts {@code libraries.zip} and adds each jar.</li>
 * <li>CustomSkinLoader's {@code TransformerBootstrap} remaps its common jar, which the hook returns already remapped.</li>
 * </ul>
 * ForgeEssentials' {@code ASMUtil} also casts {@code Launch}'s loader to {@code URLClassLoader} to read JDK classes.
 * That loader is {@code LibraryLoader}, so the read goes through {@code ClassLoader} instead.
 * <p>
 * {@code jsMacros}' {@code ExtensionClassLoader} loads Truffle, which the game loader never sees, so it extends
 * {@link CompatibleURLClassLoader} to give those classes the same fixes.
 */
@Boot
@PatchModule(classes = {
                JarLoaderModule.LIB_LOADER, JarLoaderModule.FIX_RTM, JarLoaderModule.JS_MACROS,
                JarLoaderModule.JS_MACROS_EXTENSIONS, JarLoaderModule.FORGE_ESSENTIALS,
                JarLoaderModule.FORGE_ESSENTIALS_ASM, JarLoaderModule.CUSTOM_SKIN_LOADER
        })
public final class JarLoaderModule extends CompatibilityTransformer {

    static final String LIB_LOADER = "org/minimallycorrect/libloader/LibLoader";
    static final String FIX_RTM = "com/anatawa12/fixRtm/jarInJar/JarInJarModLoader";
    static final String JS_MACROS = "xyz/wagyourtail/jsmacros/forge/client/JsMacrosEarlyRiser";
    static final String JS_MACROS_EXTENSIONS = "xyz/wagyourtail/jsmacros/core/extensions/ExtensionClassLoader";
    static final String FORGE_ESSENTIALS = "com/forgeessentials/core/preloader/FELaunchHandler";
    static final String FORGE_ESSENTIALS_ASM = "com/forgeessentials/core/preloader/asminjector/ASMUtil";
    static final String CUSTOM_SKIN_LOADER = "customskinloader/bootstrap/forge/v1/TransformerBootstrap";
    public static final List<String> TARGETS = List.of(LIB_LOADER, FIX_RTM, JS_MACROS, JS_MACROS_EXTENSIONS,
            FORGE_ESSENTIALS, FORGE_ESSENTIALS_ASM, CUSTOM_SKIN_LOADER);

    private static final String URL_CLASS_LOADER = "java/net/URLClassLoader";
    private static final String CLASS_LOADER = "java/lang/ClassLoader";
    private static final String COMPATIBLE_LOADER = "com/cleanroommc/cleanroom/compatibility/CompatibleURLClassLoader";
    private static final String RELEASE_COMMON_JAR = Descriptor.method("java/nio/file/Path", "java/nio/file/Path",
            Descriptor.STRING);

    public JarLoaderModule() {
        super("cleanroom:jar_loaders", TARGETS);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        switch (target.name()) {
            case LIB_LOADER -> editor.method("init", Descriptor.VOID_METHOD).returnVoid();
            case FIX_RTM -> editor.method("load", Descriptor.VOID_METHOD).returnVoid();
            case JS_MACROS -> editor.method("loadManifestDeps", Descriptor.VOID_METHOD).returnVoid();
            case JS_MACROS_EXTENSIONS ->
                    editor.superclass(COMPATIBLE_LOADER)
                            .allMethods()
                            .on(InstructionMatch.call(Op.INVOKESPECIAL, URL_CLASS_LOADER, null, null, null))
                            .replaceWith((invoke, code) -> code.invokeSpecial(COMPATIBLE_LOADER, invoke.memberName(),
                                    invoke.memberDescriptor()));
            case FORGE_ESSENTIALS -> {
                editor.methodsNamed("shouldExtractLibraries").returnBoolean(false);
                editor.methodsNamed("loadLibraries").returnVoid();
            }
            case FORGE_ESSENTIALS_ASM ->
                    editor.allMethods()
                            .on(InstructionMatch.checkCast(URL_CLASS_LOADER)
                                            .or(InstructionMatch.instanceOf(URL_CLASS_LOADER)))
                            .remove()
                            .on(InstructionMatch.call(null, URL_CLASS_LOADER, "getResourceAsStream", null, null))
                            .replaceWith((invoke, code) -> code.invokeVirtual(CLASS_LOADER, "getResourceAsStream",
                                    invoke.memberDescriptor()));
            default ->
                    editor.allMethods()
                            .on(InstructionMatch.callNamed("customskinloader/bootstrap/installer/CommonJarInstaller",
                                    "releaseCommonJar"))
                            .redirectToStatic(COMPATIBILITY_HOOKS, "customSkinLoaderCommonJar", RELEASE_COMMON_JAR);
        }
    }

}
