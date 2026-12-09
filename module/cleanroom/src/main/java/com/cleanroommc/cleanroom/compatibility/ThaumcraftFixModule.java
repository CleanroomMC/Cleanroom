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

import com.cleanroommc.cleanroom.boot.transform.Access;
import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.InstructionMatch;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.Set;

/**
 * Thaumcraft Fix's config class is package-private, and Forge's config manager builds it from outside the package.
 * <p>
 * Its {@code MeshLoader} patch swaps the {@code scala.NotImplementedError} Thaumcraft throws, and throws itself when
 * none is found. Cleanroom's Scala remap already points Thaumcraft at its shim, so the patch swaps the shim instead.
 * The legacy Scala remap moves the string Thaumcraft Fix holds to {@code scala211}, since it can't tell what it names.
 */
@Boot
@PatchModule(classes = ThaumcraftFixModule.TARGET, config = "thaumcraftFix")
public final class ThaumcraftFixModule extends CompatibilityTransformer {

    static final String TARGET = "thecodex6824/thaumcraftfix/common/config/ThaumcraftFixConfigImpl";
    private static final String MISC_TRANSFORMERS = "thecodex6824/thaumcraftfix/core/transformer/MiscTransformers";
    private static final Set<String> NOT_IMPLEMENTED = Set.of("Lscala/NotImplementedError;",
            "Lscala211/NotImplementedError;");
    private static final String SHIM = "Lcom/cleanroommc/cleanroom/language/scala/shim/NotImplementedError;";

    public ThaumcraftFixModule() {
        super("cleanroom:thaumcraftfix", TARGET, MISC_TRANSFORMERS);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        if (MISC_TRANSFORMERS.equals(target.name())) {
            editor.allMethods().on(InstructionMatch.stringConstantIn(NOT_IMPLEMENTED)).replaceWithConstant(SHIM);
            return;
        }
        editor.addFlags(Access.PUBLIC);
    }

}
