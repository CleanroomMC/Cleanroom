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
import com.cleanroommc.cleanroom.boot.transform.LabelRef;
import com.cleanroommc.cleanroom.boot.util.Boot;

/**
 * McJtyLib can deliver a scroll to a widget before its window is set. On a scroll, {@code Slider} finds its scrollable
 * first, and {@code AbstractContainerWidget} hands its window to its children first.
 */
@Boot
@PatchModule(classes = { McJtyLibModule.SLIDER, McJtyLibModule.CONTAINER }, config = "mcjtyLib")
public final class McJtyLibModule extends CompatibilityTransformer {

    static final String SLIDER = "mcjty/lib/gui/widgets/Slider";
    static final String CONTAINER = "mcjty/lib/gui/widgets/AbstractContainerWidget";
    private static final String WINDOW = "mcjty/lib/gui/Window";
    private static final String WIDGET = "mcjty/lib/gui/widgets/Widget";
    private static final String LIST = "java/util/List";
    private static final String ITERATOR = "java/util/Iterator";
    private static final String WITH_WINDOW = Descriptor.method(Descriptor.VOID, WINDOW);

    public McJtyLibModule() {
        super("cleanroom:mcjtylib", SLIDER, CONTAINER);
    }

    @Override
    public void transform(ClassTarget target, ClassEditor editor) {
        String self = target.name();
        boolean slider = SLIDER.equals(target.name());
        editor.method("mouseWheel", "(III)Z").atEntry(code -> {
            if (slider) {
                code.loadThis()
                        .loadThis()
                        .getField(self, "window", WINDOW)
                        .invokeVirtual(self, "findScrollable", WITH_WINDOW);
            } else {
                int iterator = code.allocateObjectLocal();
                LabelRef loop = code.newLabel();
                LabelRef done = code.newLabel();
                code.loadThis()
                        .getField(self, "children", LIST)
                        .invokeInterface(LIST, "iterator", Descriptor.method(ITERATOR))
                        .astore(iterator)
                        .bind(loop)
                        .aload(iterator)
                        .invokeInterface(ITERATOR, "hasNext", Descriptor.method(Descriptor.BOOLEAN))
                        .ifEq(done)
                        .aload(iterator)
                        .invokeInterface(ITERATOR, "next", Descriptor.method(Descriptor.OBJECT))
                        .checkCast(WIDGET)
                        .loadThis()
                        .getField(self, "window", WINDOW)
                        .invokeInterface(WIDGET, "setWindow", WITH_WINDOW)
                        .gotoLabel(loop)
                        .bind(done);
            }
        });
    }

}
