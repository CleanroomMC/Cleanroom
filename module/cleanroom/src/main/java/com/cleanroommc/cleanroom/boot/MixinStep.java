/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot;

import com.cleanroommc.cleanroom.boot.transform.ByteTransformer;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;

import org.jspecify.annotations.Nullable;

import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;

import net.minecraft.launchwrapper.IClassTransformer;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * {@code mixin}, the newest of Mixin's {@code Proxy} transformers. Mixin registers a {@code Proxy} in each phase,
 * and only the newest one applies mixins.
 */
final class MixinStep implements ByteTransformer {

    private static final Object NONE = new Object();

    private final ThreadLocal<Deque<Object>> replayable = ThreadLocal.withInitial(ArrayDeque::new);

    private volatile IClassTransformer proxy;

    private static IMixinTransformer active() {
        return (IMixinTransformer) MixinEnvironment.getCurrentEnvironment().getActiveTransformer();
    }

    @Override
    public String id() {
        return "mixin";
    }

    @Override
    public boolean handles(ClassTarget target) {
        String name = target instanceof Transforms.Target named ? named.binaryName() : target.name().replace('/', '.');
        return active().couldTransformClass(MixinEnvironment.getCurrentEnvironment(), name);
    }

    /**
     * Mixin's output also depends on which mixins apply, which {@link #replay} checks.
     */
    @Override
    public String signature() {
        return "";
    }

    /**
     * Mixin keeps what it applied until taken, so it is always taken.
     */
    @Override
    public byte[] transform(String className, byte[] bytes) {
        String name = Transforms.binaryName(className);
        byte[] out = proxy.transform(name, name, bytes);
        List<String> applied = active().takeReplayable(name);
        Deque<Object> stack = replayable.get();
        if (!stack.isEmpty()) {
            stack.pop();
            stack.push(applied == null ? NONE : applied);
        }
        return out;
    }

    /**
     * Pushes a frame before running a cached segment containing Mixin, isolating nested class loads on this thread.
     */
    void pushReplayable() {
        replayable.get().push(NONE);
    }

    /**
     * Pops what the matching {@link #transform} on this thread applied, when its output can stand for applying it
     * again.
     */
    @SuppressWarnings("unchecked")
    @Nullable
    List<String> popReplayable() {
        Deque<Object> stack = replayable.get();
        Object entry = stack.isEmpty() ? NONE : stack.pop();
        return entry == NONE ? null : (List<String>) entry;
    }

    /**
     * Stands stored output in for applying {@code mixins} again, when they are still the mixins that apply.
     */
    boolean replay(String className, List<String> mixins) {
        return active().replayMixins(MixinEnvironment.getCurrentEnvironment(), className.replace('/', '.'), mixins);
    }

    /**
     * A class that exists in no source, such as an {@code Args} subclass for {@code @ModifyArgs}.
     *
     * @param name a binary name
     * @return null when Mixin generates no class of this name
     */
    byte[] generate(String name) {
        if (proxy == null) {
            return null;
        }
        return active().generateClass(MixinEnvironment.getCurrentEnvironment(), name);
    }

    /**
     * @return whether this is the first {@code Proxy}, so the step still has to be registered
     */
    boolean offer(IClassTransformer proxy) {
        boolean first = this.proxy == null;
        this.proxy = proxy;
        return first;
    }

}
