/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.modpatch.transformer;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

final class BetterSprinting {

    private static final String TRANSFORMER_ENTITY_PLAYER_SP = "chylex.bettersprinting.system.core.TransformerEntityPlayerSP";

    private BetterSprinting() { }

    public static byte[] transform(String name, byte[] bytes) {
        if (name.equals(TRANSFORMER_ENTITY_PLAYER_SP)) {
            ClassReader reader = new ClassReader(bytes);
            ClassWriter writer = new ClassWriter(0);
            TransformerEntitySP cv = new TransformerEntitySP(writer);
            reader.accept(cv, 0);
            return writer.toByteArray();
        }
        return bytes;
    }

    private static final class TransformerEntitySP extends ClassVisitor {

        private TransformerEntitySP(ClassVisitor cv) {
            super(Opcodes.ASM9, cv);
        }

        @Override
        public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions) {
            MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
            if (name.equals("transformSprinting")) {
                mv = new TransformSprinting(mv);
            }
            return mv;
        }

        private static final class TransformSprinting extends MethodVisitor {

            private TransformSprinting(MethodVisitor mv) {
                super(Opcodes.ASM9, mv);
            }

            @Override
            public void visitIntInsn(final int opcode, final int operand) {
                if (opcode == Opcodes.SIPUSH && (operand == 130 || operand == 131)) {
                    mv.visitIntInsn(opcode, operand + 12);
                } else {
                    mv.visitIntInsn(opcode, operand);
                }
            }

        }

    }

}
