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

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Instruction;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.BranchInstruction;
import java.lang.classfile.instruction.ExceptionCatch;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.LabelTarget;
import java.lang.classfile.instruction.LoadInstruction;
import java.lang.classfile.instruction.LookupSwitchInstruction;
import java.lang.classfile.instruction.NewObjectInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.instruction.SwitchCase;
import java.lang.classfile.instruction.TableSwitchInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.constant.DynamicCallSiteDesc;
import java.lang.constant.MethodHandleDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Rewrites Cleanroom's own {@code Events.post(new E(...))} calls into {@code invokedynamic} sites that {@link Linker}
 * binds to the route or lane bus of {@code E}, so the post skips the registry lookup.
 * <p>
 * The build runs it over the compiled classes. A site is rewritten when the argument is a {@code new E(...)} right at
 * the call, or a local stored once in the method from one.
 * <p>
 * It only reads javac output, and running it twice changes nothing.
 */
public final class PostLinker {

    private static final String EVENTS = "com/cleanroommc/cleanroom/event/Events";
    private static final byte[] NEEDLE = EVENTS.getBytes(StandardCharsets.UTF_8);
    private static final ClassDesc EVENT = ClassDesc.of("com.cleanroommc.cleanroom.event.Event");
    private static final MethodTypeDesc POST_EVENT = MethodTypeDesc.of(EVENT, EVENT);
    private static final MethodTypeDesc POST_CANCELLABLE = MethodTypeDesc.of(ConstantDescs.CD_boolean,
            ClassDesc.of("com.cleanroommc.cleanroom.event.Event$Cancellable"));
    private static final ClassDesc LINKER = ClassDesc.of("com.cleanroommc.cleanroom.event.internal.Linker");
    private static final MethodTypeDesc BOOTSTRAP = MethodTypeDesc.of(ConstantDescs.CD_CallSite,
            ConstantDescs.CD_MethodHandles_Lookup, ConstantDescs.CD_String, ConstantDescs.CD_MethodType,
            ConstantDescs.CD_Class);
    private static final DirectMethodHandleDesc LINK_POST = MethodHandleDesc.ofMethod(
            DirectMethodHandleDesc.Kind.STATIC, LINKER, "post", BOOTSTRAP);

    private int sites;

    /**
     * @param args the classes directory to rewrite in place
     */
    public static void main(String[] args) throws IOException {
        PostLinker linker = new PostLinker();
        int classes = 0;
        try (Stream<Path> files = Files.walk(Path.of(args[0]))) {
            for (Path file : (Iterable<Path>) files.filter(each -> each.toString().endsWith(".class"))::iterator) {
                byte[] bytes = Files.readAllBytes(file);
                byte[] linked = linker.link(bytes);
                if (linked != bytes) {
                    Files.write(file, linked);
                    classes++;
                }
            }
        }
        System.out.println("Linked " + linker.sites + " event posts in " + classes + " classes");
    }

    private static boolean names(byte[] bytes) {
        outer:
        for (int i = 0, end = bytes.length - NEEDLE.length; i <= end; i++) {
            for (int j = 0; j < NEEDLE.length; j++) {
                if (bytes[i + j] != NEEDLE[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static boolean post(InvokeInstruction call) {
        if (call.opcode() != Opcode.INVOKESTATIC || !call.owner().asInternalName().equals(EVENTS)) {
            return false;
        }
        MethodTypeDesc type = call.typeSymbol();
        return call.name().equalsString("post") && (type.equals(POST_EVENT) || type.equals(POST_CANCELLABLE));
    }

    private static boolean constructs(InvokeInstruction call) {
        return call.opcode() == Opcode.INVOKESPECIAL && call.name().equalsString(ConstantDescs.INIT_NAME);
    }

    /**
     * Labels that code jumps to. Only these merge values from more than one path.
     */
    private static Set<Label> joins(CodeModel code, List<CodeElement> elements) {
        Set<Label> joins = new HashSet<>();
        for (CodeElement element : elements) {
            switch (element) {
                case BranchInstruction branch -> joins.add(branch.target());
                case LookupSwitchInstruction lookup -> {
                    joins.add(lookup.defaultTarget());
                    lookup.cases().stream().map(SwitchCase::target).forEach(joins::add);
                }
                case TableSwitchInstruction table -> {
                    joins.add(table.defaultTarget());
                    table.cases().stream().map(SwitchCase::target).forEach(joins::add);
                }
                case ExceptionCatch handler -> joins.add(handler.handler());
                default -> { }
            }
        }
        code.exceptionHandlers().forEach(handler -> joins.add(handler.handler()));
        return joins;
    }

    /**
     * The index of the instruction before {@code at}, or -1 when a jump target sits between them.
     */
    private static int previous(List<CodeElement> elements, int at, Set<Label> joins) {
        for (int i = at - 1; i >= 0; i--) {
            CodeElement element = elements.get(i);
            if (element instanceof LabelTarget target) {
                if (joins.contains(target.label())) {
                    return -1;
                }
            } else if (element instanceof Instruction) {
                return i;
            }
        }
        return -1;
    }

    /**
     * The {@code NEW} that the constructor call at {@code init} completes, found by pairing nested constructions
     * backwards.
     *
     * @return -1 when it is not a {@code NEW} of the same class
     */
    private static int creation(List<CodeElement> elements, int init) {
        String owner = ((InvokeInstruction) elements.get(init)).owner().asInternalName();
        int depth = 0;
        for (int i = init - 1; i >= 0; i--) {
            CodeElement element = elements.get(i);
            if (element instanceof InvokeInstruction call && constructs(call)) {
                depth++;
            } else if (element instanceof NewObjectInstruction created) {
                if (depth == 0) {
                    return created.className().asInternalName().equals(owner) ? i : -1;
                }
                depth--;
            }
        }
        return -1;
    }

    /**
     * The {@code NEW} behind a local that the method stores exactly once, straight from a constructor call. {@code javac}
     * proves the local is assigned before it is read, so that store is the only value it can hold.
     */
    private static int storedOnce(MethodModel method, List<CodeElement> elements, int slot, Set<Label> joins) {
        int parameters = method.flags().has(AccessFlag.STATIC) ? 0 : 1;
        for (ClassDesc parameter : method.methodTypeSymbol().parameterList()) {
            parameters += TypeKind.from(parameter).slotSize();
        }
        if (slot < parameters) {
            return -1;
        }
        int store = -1;
        for (int i = 0; i < elements.size(); i++) {
            if (elements.get(i) instanceof StoreInstruction each && each.slot() == slot) {
                if (store >= 0 || each.typeKind() != TypeKind.REFERENCE) {
                    return -1;
                }
                store = i;
            }
        }
        if (store < 0) {
            return -1;
        }
        int before = previous(elements, store, joins);
        if (before < 0 || !(elements.get(before) instanceof InvokeInstruction init) || !constructs(init)) {
            return -1;
        }
        return creation(elements, before);
    }

    private static CodeTransform rewrite(Map<Integer, ClassDesc> plan) {
        return CodeTransform.ofStateful(() -> new CodeTransform() {

            private int index;

            @Override
            public void accept(CodeBuilder builder, CodeElement element) {
                ClassDesc event = plan.get(index++);
                if (event == null) {
                    builder.with(element);
                } else {
                    InvokeInstruction call = (InvokeInstruction) element;
                    builder.invokedynamic(DynamicCallSiteDesc.of(LINK_POST, "post", call.typeSymbol(), event));
                }
            }

        });
    }

    /**
     * @return {@code bytes} itself when the class has no site to rewrite
     */
    public byte[] link(byte[] bytes) {
        if (!names(bytes)) {
            return bytes;
        }
        ClassFile files = ClassFile.of();
        ClassModel model = files.parse(bytes);
        Map<MethodModel, Map<Integer, ClassDesc>> plans = new IdentityHashMap<>();
        for (MethodModel method : model.methods()) {
            method.code().ifPresent(code -> {
                Map<Integer, ClassDesc> plan = plan(method, code);
                if (!plan.isEmpty()) {
                    plans.put(method, plan);
                }
            });
        }
        if (plans.isEmpty()) {
            return bytes;
        }
        ClassTransform transform = (classBuilder, element) -> {
            if (element instanceof MethodModel method && plans.containsKey(method)) {
                classBuilder.transformMethod(method, MethodTransform.transformingCode(rewrite(plans.get(method))));
            } else {
                classBuilder.with(element);
            }
        };
        sites += plans.values().stream().mapToInt(Map::size).sum();
        return files.transformClass(model, transform);
    }

    private Map<Integer, ClassDesc> plan(MethodModel method, CodeModel code) {
        List<CodeElement> elements = code.elementList();
        Set<Label> joins = joins(code, elements);
        Map<Integer, ClassDesc> plan = new HashMap<>();
        for (int at = 0; at < elements.size(); at++) {
            if (!(elements.get(at) instanceof InvokeInstruction call) || !post(call)) {
                continue;
            }
            int before = previous(elements, at, joins);
            if (before < 0) {
                continue;
            }
            int created = -1;
            if (elements.get(before) instanceof InvokeInstruction init && constructs(init)) {
                created = creation(elements, before);
            } else if (elements.get(before) instanceof LoadInstruction load && load.typeKind() == TypeKind.REFERENCE) {
                created = storedOnce(method, elements, load.slot(), joins);
            }
            if (created < 0) {
                continue;
            }
            ClassDesc event = ((NewObjectInstruction) elements.get(created)).className().asSymbol();
            plan.put(at, event);
        }
        return plan;
    }

}
