/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.bedrock.legacy;

import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.collection.objs.ObjCollection;
import com.cleanroommc.vectra.api.multimap.objs.Obj2ObjMultimap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.List;

import static org.objectweb.asm.Opcodes.ACC_FINAL;
import static org.objectweb.asm.Opcodes.ACC_PRIVATE;
import static org.objectweb.asm.Opcodes.ACC_PROTECTED;
import static org.objectweb.asm.Opcodes.ACC_PUBLIC;
import static org.objectweb.asm.Opcodes.INVOKESPECIAL;
import static org.objectweb.asm.Opcodes.INVOKEVIRTUAL;

/**
 * Forge's access transformer rules, which {@link RenameStep} applies inside its one pass.
 */
public abstract class AccessRules {

    protected static final boolean DEBUG = Boolean.getBoolean("fml.debugAccessTransformer");

    protected final Obj2ObjMultimap<String, Modifier> modifiers = Obj2ObjMultimap.list();

    /**
     * The targets as internal names, rebuilt when a target arrives
     */
    private volatile Targets targets = new Targets(0, ObjSet.of());

    /**
     * {@link #fixedAccess} that records both accesses on the rule, for {@code AccessTransformer}
     */
    protected static int getFixedAccess(int access, Modifier target) {
        target.oldAccess = access;
        return target.newAccess = fixedAccess(access, target);
    }

    protected static String toBinary(int num) {
        return String.format("%16s", Integer.toBinaryString(num)).replace(' ', '0');
    }

    private static int fixedAccess(int access, Modifier target) {
        int t = target.targetAccess;
        int ret = (access & ~7);

        switch (access & 7) {
            case ACC_PRIVATE:
                ret |= t;
                break;
            case 0: // Default
                ret |= (t != ACC_PRIVATE ? t : 0 /* Default */);
                break;
            case ACC_PROTECTED:
                ret |= (t != ACC_PRIVATE && t != 0 /* Default */ ? t : ACC_PROTECTED);
                break;
            case ACC_PUBLIC:
                ret |= (t != ACC_PRIVATE
                        && t != 0 /* Default */
                        && t != ACC_PROTECTED
                        ? t
                        : ACC_PUBLIC);
                break;
            default:
                throw new RuntimeException("Should not reach here");
        }

        if (target.changeFinal) {
            if (target.markFinal) {
                ret |= ACC_FINAL;
            } else {
                ret &= ~ACC_FINAL;
            }
        }
        return ret;
    }

    private static boolean matches(Modifier m, String name, String desc) {
        return !m.modifyClassVisibility
                && !m.desc.isEmpty()
                && (m.name.equals("*") || m.name.equals(name) && m.desc.equals(desc));
    }

    public boolean handles(String className) {
        return modifiers.containsKey(className);
    }

    public ClassVisitor visitor(String className, ClassVisitor next) {
        ObjCollection<Modifier> mods = modifiers.get(className);
        boolean opens = false;
        for (Modifier m : mods) {
            opens |= !m.desc.isEmpty() && m.targetAccess != ACC_PRIVATE;
        }
        boolean opensMethods = opens;
        return new ClassVisitor(Opcodes.ASM9, next) {

            private final ObjSet<Modifier> matchedFields = ObjSet.identity();

            private String owner;

            @Override
            public void visit(int version, int access, String name, String signature, String superName,
                    String[] interfaces) {
                owner = name;
                super.visit(version, classAccess(access), name, signature, superName, interfaces);
            }

            @Override
            public void visitInnerClass(String name, String outerName, String innerName, int access) {
                super.visitInnerClass(name, outerName, innerName, name.equals(owner) ? classAccess(access) : access);
            }

            @Override
            public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                for (Modifier m : mods) {
                    if (!m.modifyClassVisibility
                            && m.desc.isEmpty()
                            && (m.name.equals("*") || m.name.equals(name) && matchedFields.add(m))) {
                        access = apply(access, m, name, "");
                    }
                }
                return super.visitField(access, name, descriptor, signature, value);
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                    String[] exceptions) {
                for (Modifier m : mods) {
                    if (matches(m, name, descriptor)) {
                        access = apply(access, m, name, descriptor);
                    }
                }
                MethodVisitor method = super.visitMethod(access, name, descriptor, signature, exceptions);
                if (!opensMethods) {
                    return method;
                }
                return new MethodVisitor(Opcodes.ASM9, method) {

                    @Override
                    public void visitMethodInsn(int opcode, String insnOwner, String insnName, String insnDescriptor,
                            boolean isInterface) {
                        if (opcode == INVOKESPECIAL
                                && insnOwner.equals(owner)
                                && !insnName.equals("<init>")
                                && opened(insnName, insnDescriptor)) {
                            opcode = INVOKEVIRTUAL;
                        }
                        super.visitMethodInsn(opcode, insnOwner, insnName, insnDescriptor, isInterface);
                    }

                };
            }

            private int apply(int access, Modifier rule, String name, String descriptor) {
                int updated = fixedAccess(access, rule);
                if (DEBUG) {
                    String target = name.isEmpty() ? className : className + "." + name + descriptor;
                    CleanroomLog.bedrock().debug("AT {} {} -> {}", target, toBinary(access), toBinary(updated));
                }
                return updated;
            }

            private boolean opened(String name, String descriptor) {
                for (Modifier m : mods) {
                    if (m.targetAccess != ACC_PRIVATE && matches(m, name, descriptor)) {
                        return true;
                    }
                }
                return false;
            }

            private int classAccess(int access) {
                for (Modifier m : mods) {
                    if (m.modifyClassVisibility) {
                        access = apply(access, m, "", "");
                    }
                }
                return access;
            }

        };
    }

    /**
     * Appends canonical sorted rule strings for cache signature hashing.
     */
    void appendRules(List<String> out) {
        modifiers.keyStream().forEach(cls -> {
            for (Modifier m : modifiers.get(cls)) {
                out.add(cls + "|" + m.name + "|" + m.desc + "|" + m.targetAccess + "|" + m.changeFinal + "|"
                                + m.markFinal + "|" + m.modifyClassVisibility);
            }
        });
    }

    /**
     * {@link #handles} for an internal name, without building the binary one.
     */
    boolean targets(String internalName) {
        Targets current = targets;
        if (current.count != modifiers.keyCount()) {
            ObjSet<String> names = ObjSet.create();
            int count = modifiers.keyCount();
            modifiers.keyStream().forEach(name -> names.add(name.replace('.', '/')));
            targets = current = new Targets(count, names);
        }
        return current.names.contains(internalName);
    }

    private record Targets(int count, ObjSet<String> names) { }

    public static class Modifier {

        public String name = "";
        public String desc = "";
        public int oldAccess = 0;
        public int newAccess = 0;
        public int targetAccess = 0;
        public boolean changeFinal = false;
        public boolean markFinal = false;
        public boolean modifyClassVisibility;

        public void setTargetAccess(String name) {
            if (name.startsWith("public")) {
                targetAccess = ACC_PUBLIC;
            } else if (name.startsWith("private")) {
                targetAccess = ACC_PRIVATE;
            } else if (name.startsWith("protected")) {
                targetAccess = ACC_PROTECTED;
            }

            if (name.endsWith("-f")) {
                changeFinal = true;
                markFinal = false;
            } else if (name.endsWith("+f")) {
                changeFinal = true;
                markFinal = true;
            }
        }

    }

}
