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
import com.cleanroommc.cleanroom.boot.transform.ClassView;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.util.Boot;

import java.util.Objects;

/**
 * OpenModsLib builds every network event it receives through a no-arg constructor, which Forge used to inject into
 * each event. OpenBlocks' owner change event is the only network event without one.
 */
@Boot
@PatchModule(classes = OpenModsModule.TARGET, config = "openMods")
public final class OpenModsModule extends CompatibilityTransformer {

    static final String TARGET = "openblocks/common/entity/EntityMiniMe$OwnerChangeEvent";

    public OpenModsModule() {
        super("cleanroom:openmods", TARGET);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        ClassView view = editor.view();
        if (view.hasConstructor(Descriptor.VOID_METHOD)) {
            return;
        }
        String parent = Objects.requireNonNull(view.superDescriptor(), "Missing superclass on " + target.name());
        editor.addNoArgConstructor(Access.PUBLIC, parent);
    }

}
