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

import org.jspecify.annotations.Nullable;

import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What {@link SidedStep} and Forge's {@code SideTransformer} share.
 */
public final class SideStripping {

    private static final String LAMBDA_METAFACTORY = "java/lang/invoke/LambdaMetafactory";
    private static final String SIDE_ONLY = "Lnet/minecraftforge/fml/relauncher/SideOnly;";

    private SideStripping() { }

    /**
     * @return the side a {@code @SideOnly} among the annotations names, or null without one
     */
    public static @Nullable String sideOnly(@Nullable List<AnnotationNode> annotations) {
        if (annotations == null) {
            return null;
        }
        for (AnnotationNode annotation : annotations) {
            if (SIDE_ONLY.equals(annotation.desc) && annotation.values != null) {
                for (int i = 0; i < annotation.values.size() - 1; i += 2) {
                    if ("value".equals(annotation.values.get(i))
                            && annotation.values.get(i + 1) instanceof String[] value) {
                        return value[1];
                    }
                }
            }
        }
        return null;
    }

    /**
     * Removes the synthetic lambda bodies that only {@code dropped} methods use, through any depth of nested lambdas.
     *
     * @param dropped methods already removed from the class, or lambda bodies to remove with the ones they use
     */
    public static void dropLambdas(ClassNode node, Collection<MethodNode> dropped) {
        if (dropped.isEmpty()) {
            return;
        }
        Map<String, MethodNode> byKey = HashMap.newHashMap(node.methods.size());
        for (MethodNode method : node.methods) {
            byKey.put(method.name + method.desc, method);
        }

        Set<MethodNode> candidates = new HashSet<>(dropped);
        Deque<MethodNode> queue = new ArrayDeque<>(dropped);
        while (!queue.isEmpty()) {
            for (AbstractInsnNode insn : queue.removeFirst().instructions) {
                if (insn instanceof InvokeDynamicInsnNode indy && isLambda(indy)) {
                    MethodNode target = target(node, byKey, indy.bsmArgs[1]);
                    if (target != null && (target.access & Opcodes.ACC_SYNTHETIC) != 0 && candidates.add(target)) {
                        queue.addLast(target);
                    }
                }
            }
        }

        Set<MethodNode> reachable = new HashSet<>();
        for (MethodNode method : node.methods) {
            // It names every serializable lambda of the class
            if (!candidates.contains(method) && !method.name.equals("$deserializeLambda$")) {
                queue.addLast(method);
            }
        }
        while (!queue.isEmpty()) {
            for (AbstractInsnNode insn : queue.removeFirst().instructions) {
                if (insn instanceof MethodInsnNode call && call.owner.equals(node.name)) {
                    reach(byKey.get(call.name + call.desc), candidates, reachable, queue);
                } else if (insn instanceof InvokeDynamicInsnNode indy) {
                    for (Object arg : indy.bsmArgs) {
                        reach(target(node, byKey, arg), candidates, reachable, queue);
                    }
                }
            }
        }
        node.methods.removeIf(method -> candidates.contains(method) && !reachable.contains(method));
    }

    static boolean isLambda(InvokeDynamicInsnNode indy) {
        return LAMBDA_METAFACTORY.equals(indy.bsm.getOwner())
                && ("metafactory".equals(indy.bsm.getName()) || "altMetafactory".equals(indy.bsm.getName()));
    }

    /**
     * @return the class's own method a bootstrap argument is a handle to, or null
     */
    static @Nullable MethodNode target(ClassNode node, Map<String, MethodNode> byKey, Object argument) {
        return argument instanceof Handle handle && handle.getOwner().equals(node.name)
                ? byKey.get(handle.getName() + handle.getDesc())
                : null;
    }

    private static void reach(@Nullable MethodNode target, Set<MethodNode> candidates, Set<MethodNode> reachable,
            Deque<MethodNode> queue) {
        if (target != null && candidates.contains(target) && reachable.add(target)) {
            queue.addLast(target);
        }
    }

}
