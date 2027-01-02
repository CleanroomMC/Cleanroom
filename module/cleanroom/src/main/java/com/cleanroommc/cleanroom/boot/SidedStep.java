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
import com.cleanroommc.cleanroom.boot.transform.PoolFilter;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import org.jspecify.annotations.Nullable;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.LookupSwitchInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TableSwitchInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Strips inactive-side inline lambdas and method references passed directly to {@code Sided.onClient/onServer},
 * {@code ModSetup.onClient/onServer}, and {@code ClientModSetup.onClient/onServer} so opposite-side types never fail
 * class verification or linking.
 */
final class SidedStep implements ByteTransformer {

    private static final String SIDED = "com/cleanroommc/cleanroom/util/Sided";
    private static final String MOD_SETUP = "com/cleanroommc/cleanroom/mod/ModSetup";
    private static final String CLIENT_MOD_SETUP = "com/cleanroommc/cleanroom/mod/ClientModSetup";
    private static final String RUNNABLE_VOID = "(Ljava/lang/Runnable;)V";
    private static final String MOD_SETUP_DESC = "(Ljava/lang/Runnable;)Lcom/cleanroommc/cleanroom/mod/ModSetup;";
    private static final String CLIENT_MOD_SETUP_DESC = "(Ljava/lang/Runnable;)Lcom/cleanroommc/cleanroom/mod/ClientModSetup;";
    private static final String RUNNABLE_INTERNAL = "java/lang/Runnable";
    private static final PoolFilter FILTER = PoolFilter
            .containsAnyUtf8(SIDED, MOD_SETUP, CLIENT_MOD_SETUP)
            .and(PoolFilter.containsAnyUtf8("onClient", "onServer"));

    private final boolean client;
    private final boolean development;

    SidedStep(boolean client, boolean development) {
        this.client = client;
        this.development = development;
    }

    static void register(GameLoader loader, boolean client, boolean development) {
        loader.register(new SidedStep(client, development), ByteTransformer.Band.BEFORE_MIXIN, Integer.MIN_VALUE + 1);
    }

    private static boolean isSidedCall(MethodInsnNode call) {
        if (!"onClient".equals(call.name) && !"onServer".equals(call.name)) {
            return false;
        }
        int opcode = call.getOpcode();
        if (opcode == Opcodes.INVOKESTATIC && SIDED.equals(call.owner) && RUNNABLE_VOID.equals(call.desc)) {
            return true;
        }
        if (opcode == Opcodes.INVOKEINTERFACE) {
            return MOD_SETUP.equals(call.owner) && MOD_SETUP_DESC.equals(call.desc)
                    || CLIENT_MOD_SETUP.equals(call.owner) && CLIENT_MOD_SETUP_DESC.equals(call.desc);
        }
        return false;
    }

    private static @Nullable AbstractInsnNode previousInstruction(AbstractInsnNode call,
            Set<LabelNode> referencedLabels) {
        for (AbstractInsnNode insn = call.getPrevious(); insn != null; insn = insn.getPrevious()) {
            if (insn instanceof LineNumberNode) {
                continue;
            }
            if (insn instanceof FrameNode) {
                return null;
            }
            if (insn instanceof LabelNode label) {
                if (referencedLabels.contains(label)) {
                    return null;
                }
                continue;
            }
            return insn;
        }
        return null;
    }

    private static Set<LabelNode> referencedLabels(MethodNode method) {
        Set<LabelNode> labels = new HashSet<>();
        for (TryCatchBlockNode block : method.tryCatchBlocks) {
            labels.add(block.start);
            labels.add(block.end);
            labels.add(block.handler);
        }
        for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn instanceof JumpInsnNode jump) {
                labels.add(jump.label);
            } else if (insn instanceof TableSwitchInsnNode table) {
                labels.add(table.dflt);
                labels.addAll(table.labels);
            } else if (insn instanceof LookupSwitchInsnNode lookup) {
                labels.add(lookup.dflt);
                labels.addAll(lookup.labels);
            } else if (insn instanceof FrameNode) {
                for (AbstractInsnNode prev = insn.getPrevious(); prev != null; prev = prev.getPrevious()) {
                    if (prev instanceof LineNumberNode) {
                        continue;
                    }
                    if (prev instanceof LabelNode label) {
                        labels.add(label);
                    }
                    break;
                }
            }
        }
        return labels;
    }

    private static @Nullable InvokeDynamicInsnNode asRunnableLambda(@Nullable AbstractInsnNode insn) {
        return insn instanceof InvokeDynamicInsnNode indy
                && SideStripping.isLambda(indy)
                && RUNNABLE_INTERNAL.equals(Type.getReturnType(indy.desc).getInternalName())
                ? indy
                : null;
    }

    @Override
    public String id() {
        return "cleanroom:sided";
    }

    @Override
    public String signature() {
        return "1:" + (client ? "C" : "S") + ":" + (development ? "D" : "P");
    }

    @Override
    public boolean handles(ClassTarget target) {
        return target.source() != null && target.source().cleanroomMod();
    }

    @Override
    public byte[] transform(String className, byte[] bytes) {
        if (!FILTER.matches(bytes)) {
            return bytes;
        }
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);

        Map<String, MethodNode> byKey = new HashMap<>(node.methods.size() * 2);
        for (MethodNode method : node.methods) {
            byKey.put(method.name + method.desc, method);
        }

        boolean dirty = false;
        Set<MethodNode> candidates = new HashSet<>();

        for (MethodNode method : node.methods) {
            Set<LabelNode> referencedLabels = null;
            for (AbstractInsnNode insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (!(insn instanceof MethodInsnNode call) || !isSidedCall(call)) {
                    continue;
                }
                boolean targetClient = "onClient".equals(call.name);
                boolean active = targetClient == client;

                if (referencedLabels == null) {
                    referencedLabels = referencedLabels(method);
                }
                AbstractInsnNode prev = previousInstruction(call, referencedLabels);
                InvokeDynamicInsnNode indy = asRunnableLambda(prev);
                if (indy == null) {
                    if (development) {
                        CleanroomLog.boot()
                                .warn("Pass a lambda or method reference directly to {} in {}.{} so the inactive side "
                                                + "can be stripped safely",
                                        call.name, className, method.name);
                    }
                    continue;
                }

                MethodNode target = SideStripping.target(node, byKey, indy.bsmArgs[1]);
                boolean synthetic = target != null && (target.access & Opcodes.ACC_SYNTHETIC) != 0;
                if (development && target != null && !synthetic) {
                    String expectedSide = targetClient ? "CLIENT" : "SERVER";
                    if (!expectedSide.equals(SideStripping.sideOnly(target.visibleAnnotations))) {
                        CleanroomLog.boot()
                                .warn("Method reference {}.{} passed to {} in {}.{} is not synthetic or "
                                                + "@SideOnly(Side.{}). Inline the lambda, move it to a sided class, "
                                                + "or annotate it @SideOnly(Side.{})",
                                        node.name, target.name, call.name, className, method.name, expectedSide,
                                        expectedSide);
                    }
                }

                if (!active) {
                    Type[] args = Type.getArgumentTypes(indy.desc);
                    for (int i = args.length - 1; i >= 0; i--) {
                        method.instructions.insertBefore(indy,
                                new InsnNode(args[i].getSize() == 2 ? Opcodes.POP2 : Opcodes.POP));
                    }
                    method.instructions.insertBefore(indy, new InsnNode(Opcodes.ACONST_NULL));
                    method.instructions.remove(indy);
                    dirty = true;

                    if (synthetic) {
                        candidates.add(target);
                    }
                }
            }
        }

        if (!dirty) {
            return bytes;
        }

        SideStripping.dropLambdas(node, candidates);

        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

}
