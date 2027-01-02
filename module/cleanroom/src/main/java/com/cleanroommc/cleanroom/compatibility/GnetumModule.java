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

import com.cleanroommc.cleanroom.boot.transform.CodeCursor;
import com.cleanroommc.cleanroom.boot.transform.CodeEmitter;
import com.cleanroommc.cleanroom.boot.transform.Descriptor;
import com.cleanroommc.cleanroom.boot.transform.InstructionView;
import com.cleanroommc.cleanroom.boot.util.Boot;

/**
 * Gnetum filters overlay listeners by mod and tracks the current HUD element. It only hands the array to
 * another mod on failure, so normal rendering can leave the lane eligible for direct dispatch.
 */
@Boot
@PatchModule(classes = GnetumModule.TARGET)
public final class GnetumModule extends CompatibilityTransformer {

    static final String TARGET = "me/decce/gnetum/mixins/early/GuiIngameForgeMixin";
    private static final String LIST = "net/minecraftforge/fml/common/eventhandler/ListenerList";
    private static final String HANDLER_NAME = "net/minecraftforge/fml/common/eventhandler/IEventExceptionHandler";
    private static final String GET_DESC = "(I)[Lnet/minecraftforge/fml/common/eventhandler/IEventListener;";
    private static final String LANE = "com/cleanroommc/cleanroom/event/internal/Lane";
    private static final String DISPATCHED = "(L" + LIST + ";I" + GET_DESC.substring(GET_DESC.indexOf(')'));
    private static final String LANE_TYPE = Descriptor.method(LANE, Descriptor.INT);

    public GnetumModule() {
        super("cleanroom:gnetum", editor -> editor.methodsNamed("gnetum$postEvent").code(Overlay::new), TARGET);
    }

    private static final class Overlay implements CodeCursor {

        private int list = -1;
        private int bus;

        @Override
        public void accept(InstructionView call, CodeEmitter code) {
            if (call.isInvoke()) {
                if (LIST.equals(call.owner())
                        && "getListeners".equals(call.memberName())
                        && GET_DESC.equals(call.memberDescriptor())) {
                    list = code.allocateObjectLocal();
                    bus = code.allocateIntLocal();
                    code.dup2().istore(bus).astore(list).invokeStatic(LANE, "dispatched", DISPATCHED);
                    return;
                }
                if (list != -1 && HANDLER_NAME.equals(call.owner()) && "handleException".equals(call.memberName())) {
                    code.aload(list)
                            .iload(bus)
                            .invokeVirtual(LIST, "lane", LANE_TYPE)
                            .invokeVirtual(LANE, "markExposed", Descriptor.VOID_METHOD);
                }
            }
            code.emitOriginal(call);
        }

    }

}
