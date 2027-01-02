/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.event.internal;

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.HideFromUserdev;

import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.eventhandler.ASMEventHandler;
import net.minecraftforge.fml.common.eventhandler.Event;
import net.minecraftforge.fml.common.eventhandler.EventBus;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.IEventListener;

import java.lang.annotation.Annotation;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicConstantDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * Delivers one Forge lane with straight-line code. Each listener becomes its own call site over a constant, so the JIT
 * can inline the subscriber while each slot still observes replacements made during the post.
 */
@HideFromUserdev
public abstract class Dispatcher {

    private static final String MIXIN_MERGED = "org.spongepowered.asm.mixin.transformer.meta.MixinMerged";

    static final boolean ENABLED = !Boolean.getBoolean("cleanroom.events.noDirectDispatch")
            && untouched(Event.class)
            && untouched(EventBus.class)
            && untouched(ASMEventHandler.class)
            && untouched(ASMEventHandler.Handler.class);
    /**
     * Posts a lane takes on the array loop before it gets a dispatcher.
     */
    static final int COMPILE_AFTER = 1024;

    private static final int SLOTS_PER_METHOD = 16;
    // Generating a long lane takes milliseconds, so it stays off the posting thread
    private static final Executor COMPILER = Executors.newSingleThreadExecutor(Thread.ofPlatform()
                    .name("cleanroom-events-compiler-", 0)
                    .daemon()
                    .priority(Thread.MIN_PRIORITY)
                    .factory());
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();
    private static final ClassDesc CD_DISPATCHER = ClassDesc.of(Dispatcher.class.getName());
    private static final ClassDesc CD_SELF = ClassDesc.of(Dispatcher.class.getPackageName() + ".LaneDispatcher");
    private static final ClassDesc CD_EVENT = ClassDesc.of(Event.class.getName());
    private static final ClassDesc CD_SLOT = ClassDesc.of(Slot.class.getName());
    private static final ClassDesc CD_LISTENER = ClassDesc.of(IEventListener.class.getName());
    private static final MethodTypeDesc MTD_EVENT = MethodTypeDesc.of(ConstantDescs.CD_void, CD_EVENT);
    private static final MethodTypeDesc MTD_LISTENERS = MethodTypeDesc.of(ConstantDescs.CD_void,
            CD_LISTENER.arrayType());
    private static final DirectMethodHandleDesc CLASS_DATA_AT = ConstantDescs.ofConstantBootstrap(
            ConstantDescs.CD_MethodHandles, "classDataAt", ConstantDescs.CD_Object, ConstantDescs.CD_int);

    /**
     * The array captured by this dispatcher, including any edits made during the post.
     */
    public final IEventListener[] listeners;

    protected Dispatcher(IEventListener[] listeners) {
        this.listeners = listeners;
    }

    public abstract void dispatch(Event event);

    /**
     * Whether no mixin injects into or overwrites a class's methods. Profilers such as LagGoggles Reborn wrap each
     * listener call inside the post loop, so they need the loop to run. Accessor methods leave dispatch alone.
     */
    private static boolean untouched(Class<?> type) {
        if (type.getClassLoader() instanceof GameLoader loader) {
            return !loader.dispatchChanged();
        }
        for (Method method : type.getDeclaredMethods()) {
            for (Annotation annotation : method.getDeclaredAnnotations()) {
                if (annotation.annotationType().getName().equals(MIXIN_MERGED)
                        && (type == Event.class
                                ? method.getName().equals("getListenerList")
                                : method.getName().indexOf('$') >= 0
                                        || method.getName().equals("post")
                                        || method.getName().equals("invoke"))) {
                    CleanroomLog.events()
                            .info("Direct event dispatch is off, a mixin changed {}.{}", type.getName(),
                                    method.getName());
                    return false;
                }
            }
        }
        return true;
    }

    static void schedule(Lane lane, IEventListener[] listeners) {
        COMPILER.execute(() -> {
            try {
                lane.publish(listeners, compile(listeners));
            } catch (RuntimeException | LinkageError failure) {
                CleanroomLog.events()
                        .warn("Could not compile a dispatcher for {}, its posts keep the loop", lane.route().type(),
                                failure);
            }
        });
    }

    private static Dispatcher compile(IEventListener[] listeners) {
        List<Slot> constants = new ArrayList<>(listeners.length);
        int methods = (listeners.length + SLOTS_PER_METHOD - 1) / SLOTS_PER_METHOD;
        byte[] bytes = ClassFile.of().build(CD_SELF, type -> {
            type.withSuperclass(CD_DISPATCHER).withFlags(ClassFile.ACC_FINAL | ClassFile.ACC_SYNTHETIC);
            type.withMethodBody(ConstantDescs.INIT_NAME, MTD_LISTENERS, ClassFile.ACC_PUBLIC,
                    code -> code
                            .aload(0)
                            .aload(1)
                            .invokespecial(CD_DISPATCHER, ConstantDescs.INIT_NAME, MTD_LISTENERS)
                            .return_());
            type.withMethodBody("dispatch", MTD_EVENT, ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL, code -> {
                for (int method = 0; method < methods; method++) {
                    code.aload(1).invokestatic(CD_SELF, "slots" + method, MTD_EVENT);
                }
                code.return_();
            });
            for (int method = 0; method < methods; method++) {
                int from = method * SLOTS_PER_METHOD;
                int to = Math.min(listeners.length, from + SLOTS_PER_METHOD);
                type.withMethodBody("slots" + method, MTD_EVENT, ClassFile.ACC_STATIC | ClassFile.ACC_PRIVATE,
                        code -> slots(code, listeners, from, to, constants));
            }
        });
        try {
            Class<?> type = LOOKUP.defineHiddenClassWithClassData(bytes, constants, true).lookupClass();
            return (Dispatcher) type.getConstructor(IEventListener[].class).newInstance((Object) listeners);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not define a lane dispatcher", failure);
        }
    }

    private static void slots(CodeBuilder code, IEventListener[] listeners, int from, int to, List<Slot> constants) {
        boolean separate = listeners.length > 2 * SLOTS_PER_METHOD && to - from == SLOTS_PER_METHOD;
        for (int index = from; index < to; index++) {
            IEventListener listener = listeners[index];
            boolean handler = listener.getClass() == ASMEventHandler.class;
            separate &= handler || listener instanceof EventPriority;
            MethodHandle callback = handler ? ((ASMEventHandler) listener).directCallback() : null;
            constants.add(new Slot(listeners, index, listener, callback));
            code.ldc(DynamicConstantDesc.ofNamed(CLASS_DATA_AT, ConstantDescs.DEFAULT_NAME, CD_SLOT, index))
                    .aload(0)
                    .invokevirtual(CD_SLOT, "invoke", MTD_EVENT);
        }

        // Above HotSpot's default 325-byte inline limit, C2 gives each block its own inlining budget
        if (separate) {
            for (int i = 0; i < 256; i++) {
                code.nop();
            }
        }
        code.return_();
    }

    record Slot(IEventListener[] listeners, int index, IEventListener expected, @Nullable MethodHandle callback) {

        void invoke(Event event) {
            try {
                IEventListener current = listeners[index];
                if (current != expected) {
                    current.invoke(event);
                } else if (callback == null) {
                    expected.invoke(event);
                } else if (((ASMEventHandler) expected).prepareDelivery(event)) {
                    callback.invokeExact(event);
                }
            } catch (Throwable failure) {
                throw new Failure(index, failure);
            }
        }

    }

    /**
     * A listener failed. Carries its slot for {@link net.minecraftforge.fml.common.eventhandler.IEventExceptionHandler}.
     */
    public static final class Failure extends RuntimeException {

        public final int index;

        public Failure(int index, Throwable cause) {
            super(null, cause, false, false);
            this.index = index;
        }

    }

}
