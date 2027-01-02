/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.transform;

import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPlan;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformEngine;

import org.junit.jupiter.api.Test;

import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.Instruction;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class TransformDifferentialTest {

    private static final ClassDesc FIXTURE = ClassDesc.of("com.cleanroommc.cleanroom.boot.transform.DiffFixture");
    private static final ClassDesc HOOK = ClassDesc.of(TransformDifferentialTest.class.getName());
    private static final ClassFile CF = ClassFile.of();

    public static int bump(int x) {
        return x + 10;
    }

    public static long forwardLong(long a, double b, int c) {
        return a + (long) b + c;
    }

    public static int fail() {
        throw new IllegalStateException("boom");
    }

    private static byte[] buildFixture() {
        return CF.build(FIXTURE, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC);
            cb.with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(ClassDesc.of("java.lang.Deprecated"),
                    AnnotationElement.ofString("since", "old-ver"))));
            cb.withField("secret", ConstantDescs.CD_int, ClassFile.ACC_PRIVATE);
            cb.withField("sink", ConstantDescs.CD_int, ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC);
            cb.withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC,
                    code -> code.aload(0)
                            .invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME, ConstantDescs.MTD_void)
                            .return_());
            cb.withMethodBody("flagValue", MethodTypeDesc.of(ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code.iconst_0().ireturn());
            cb.withMethodBody("branchPick", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_boolean),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                    code -> {
                        var t = code.newLabel();
                        code.iload(0).ifne(t).bipush(1).ireturn().labelBinding(t).bipush(2).ireturn();
                    });
            cb.withMethodBody("afterAnchor", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_boolean),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                    code -> {
                        var skip = code.newLabel();
                        code.iload(0).ifeq(skip).bipush(21).ireturn().labelBinding(skip).bipush(5).ireturn();
                    });
            cb.withMethodBody("pair", MethodTypeDesc.of(ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code.iconst_1().iconst_2().isub().ireturn());
            cb.withMethodBody("greeting", MethodTypeDesc.of(ConstantDescs.CD_String),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code.ldc("hello").areturn());
            cb.withMethodBody("wideDelegate", MethodTypeDesc.of(ConstantDescs.CD_long, ConstantDescs.CD_long,
                            ConstantDescs.CD_double, ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code.lconst_0().lreturn());
            cb.withMethodBody("guardTarget", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code.iload(0).ireturn());
            cb.withMethodBody("returnMap", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code.iload(0).ireturn());
            cb.withMethodBody("withOuterCatch", MethodTypeDesc.of(ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code.trying(t -> t.invokestatic(HOOK, "fail",
                                    MethodTypeDesc.of(ConstantDescs.CD_int))
                                    .ireturn(),
                            f -> f.catchingAll(c -> c.pop().bipush(-1).ireturn())));
            cb.withMethodBody("liftSource", MethodTypeDesc.of(ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code
                            .bipush(3)
                            .bipush(4)
                            .iadd()
                            .putstatic(FIXTURE, "sink", ConstantDescs.CD_int)
                            .iconst_0()
                            .ireturn());
        });
    }

    /**
     * Applies {@code edit} to a method made of {@code body} and returns its opcodes, the same in every backend.
     */
    private static String edited(int constants, Consumer<CodeBuilder> body, Consumer<ClassEditor> edit) {
        byte[] input = CF.build(FIXTURE, cb -> {
            for (int i = 0; i < constants; i++) {
                cb.constantPool().stringEntry("constant" + i);
            }
            cb.withMethodBody("m", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, body);
        });
        CompiledPlan plan = TransformPlan.build(edit).unwrap();
        List<String> results = Arrays.stream(TransformEngine.Mode.values())
                .map(mode -> CF.parse(new TransformEngine(CF, (_, _) -> "java/lang/Object", mode).apply(plan, input))
                        .methods()
                        .getFirst()
                        .code()
                        .orElseThrow()
                        .elementStream()
                        .filter(Instruction.class::isInstance)
                        .map(element -> element instanceof InvokeInstruction call
                                ? call.name().stringValue()
                                : ((Instruction) element).opcode().name())
                        .collect(Collectors.joining(" ")))
                .distinct()
                .toList();
        assertThat(results).hasSize(1);
        return results.getFirst();
    }

    private static CodeBuilder call(CodeBuilder code, String name) {
        return code.invokestatic(HOOK, name, ConstantDescs.MTD_void);
    }

    @Test
    void rulesOnlySeeTheOriginalInstructions() {
        InstructionMatch zero = InstructionMatch.opcode(Op.ICONST_0);
        InstructionMatch one = InstructionMatch.opcode(Op.ICONST_1);

        assertThat(edited(0, code -> code.iconst_0().iconst_1().iadd().ireturn(),
                editor -> editor.allMethods()
                        .on(zero)
                        .replaceWithInt(1)
                        .on(one)
                        .replaceWithInt(0))).isEqualTo("ICONST_1 ICONST_0 IADD IRETURN");
        assertThat(edited(0, code -> code.iconst_0().iconst_1().iadd().ireturn(), editor -> {
            editor.methodsNamed("m").on(zero).replaceWithInt(2);
            editor.allMethods().on(one).replaceWithInt(3).on(InstructionMatch.opcode(Op.IADD)).replaceWithOp(Op.ISUB);
        })).isEqualTo("ICONST_2 ICONST_3 ISUB IRETURN");
        assertThat(edited(0, code -> code.iconst_0().iconst_0().iconst_0().iadd().iadd().ireturn(),
                editor -> editor.allMethods()
                        .sequence(zero, zero)
                        .replaceFirstWithOp(Op.ICONST_5))).isEqualTo("ICONST_5 ICONST_0 ICONST_0 IADD IADD IRETURN");
    }

    @Test
    void anOpcodeMatchesEveryEncodingOfIt() {
        InstructionMatch one = InstructionMatch.opcode(Op.ICONST_1);

        assertThat(edited(0, code -> code.iload(0).iconst_1().iadd().ireturn(),
                editor -> editor.allMethods()
                        .after(InstructionMatch.opcode(Op.ILOAD))
                        .next(one)
                        .replaceWithInt(4))).isEqualTo("ILOAD_0 ICONST_4 IADD IRETURN");
        assertThat(edited(300, code -> code.ldc("anchor").iconst_1().swap().pop().ireturn(),
                editor -> editor.allMethods()
                        .after(InstructionMatch.opcode(Op.LDC))
                        .next(one)
                        .replaceWithInt(4))).endsWith("ICONST_4 SWAP POP IRETURN");
    }

    @Test
    void tier0ClassFileAndAsmAgreeOnFlagOpcodeBranchAfterPairAndStringEdits() throws Throwable {
        byte[] input = buildFixture();
        TransformPlan plan = TransformPlan.build(editor -> {
            editor.field("secret").makePublic();
            editor.method("flagValue", "()I").on(InstructionMatch.opcode(Op.ICONST_0)).replaceWithOp(Op.ICONST_1);
            editor.method("branchPick", "(Z)I").on(InstructionMatch.opcode(Op.IFNE)).invertBranch();
            editor.method("afterAnchor", "(Z)I")
                    .after(InstructionMatch.opcode(Op.IFEQ))
                    .next(InstructionMatch.opcode(Op.BIPUSH))
                    .once()
                    .replaceWithInt(9);
            editor.method("pair", "()I")
                    .sequence(InstructionMatch.opcode(Op.ICONST_1), InstructionMatch.opcode(Op.ICONST_2))
                    .replaceFirstWithOp(Op.ICONST_5);
        });
        assertThat(plan.unwrap().surgical).isTrue();

        TransformEngine tier0 = new TransformEngine(CF, (_, _) -> "java/lang/Object", TransformEngine.Mode.TIER0);
        TransformEngine asm = new TransformEngine(CF, (_, _) -> "java/lang/Object", TransformEngine.Mode.ASM);
        byte[] b0 = tier0.apply(plan.unwrap(), input);
        byte[] ba = asm.apply(plan.unwrap(), input);
        assertThat(CF.verify(b0)).isEmpty();
        assertThat(CF.verify(ba)).isEmpty();

        Class<?> c0 = MethodHandles.lookup().defineHiddenClass(b0, true).lookupClass();
        Class<?> ca = MethodHandles.lookup().defineHiddenClass(ba, true).lookupClass();
        assertThat(java.lang.reflect.Modifier.isPublic(c0.getDeclaredField("secret").getModifiers())).isTrue();
        assertThat(c0.getMethod("flagValue").invoke(null))
                .isEqualTo(ca.getMethod("flagValue").invoke(null))
                .isEqualTo(1);
        assertThat(c0.getMethod("branchPick", boolean.class).invoke(null, true))
                .isEqualTo(ca.getMethod("branchPick", boolean.class).invoke(null, true))
                .isEqualTo(1);
        assertThat(c0.getMethod("afterAnchor", boolean.class).invoke(null, true))
                .isEqualTo(ca.getMethod("afterAnchor", boolean.class).invoke(null, true))
                .isEqualTo(9);
        assertThat(c0.getMethod("pair").invoke(null)).isEqualTo(ca.getMethod("pair").invoke(null)).isEqualTo(3);

        // String literal swap across Tier-0 and Tier-2 ASM
        TransformPlan strPlan = TransformPlan.build(editor -> editor.allMethods()
                .replaceStringConstant("hello", "world!"));
        byte[] s0 = tier0.apply(strPlan.unwrap(), input);
        byte[] sa = asm.apply(strPlan.unwrap(), input);
        assertThat(CF.verify(s0)).isEmpty();
        assertThat(CF.verify(sa)).isEmpty();
        assertThat(MethodHandles.lookup().defineHiddenClass(s0, true).lookupClass().getMethod("greeting").invoke(null))
                .isEqualTo(MethodHandles.lookup()
                                .defineHiddenClass(sa, true)
                                .lookupClass()
                                .getMethod("greeting")
                                .invoke(null))
                .isEqualTo("world!");

        // ClassFile backend vs ASM backend for member edits
        TransformPlan memberPlan = TransformPlan.build(editor -> {
            editor.field("secret").annotations(a -> a.add("Ljava/lang/Deprecated;", true, Map.of("since", "field")));
            editor.method("flagValue", "()I")
                    .annotations(a -> a.add("Ljava/lang/Deprecated;", true, Map.of("since", "method")));
            editor.removeMethod("greeting", "()Ljava/lang/String;");
        });
        assertThat(memberPlan.unwrap().memberOnly).isTrue();
        byte[] mc = new TransformEngine(CF, (_, _) -> "java/lang/Object", TransformEngine.Mode.CLASSFILE).apply(
                memberPlan.unwrap(), input);
        byte[] ma = asm.apply(memberPlan.unwrap(), input);
        for (byte[] out : new byte[][] { mc, ma }) {
            assertThat(CF.verify(out)).isEmpty();
            Class<?> edited = MethodHandles.lookup().defineHiddenClass(out, true).lookupClass();
            assertThat(edited.getDeclaredField("secret").getAnnotation(Deprecated.class).since()).isEqualTo("field");
            assertThat(edited.getMethod("flagValue").getAnnotation(Deprecated.class).since()).isEqualTo("method");
            assertThat(edited.getDeclaredMethods()).noneMatch(method -> method.getName().equals("greeting"));
        }
    }

    @Test
    void supportsDelegateGuardReturnMapExceptionPrecedenceAndCaptureLift() throws Throwable {
        byte[] input = buildFixture();
        CodeCapture lifted = new CodeCapture();
        String hookOwner = TransformDifferentialTest.class.getName().replace('.', '/');
        String fixtureOwner = "com/cleanroommc/cleanroom/boot/transform/DiffFixture";
        TransformPlan plan = TransformPlan.build(editor -> {
            editor.method("wideDelegate", "(JDI)J").delegateToStatic(hookOwner, "forwardLong", "(JDI)J");
            editor.method("guardTarget", "(I)I")
                    .guardEntry(code -> code.iload(0), Op.IFNE, code -> code.pushInt(99).ireturn());
            editor.method("returnMap", "(I)I").mapReturnValue(hookOwner, "bump", "(I)I");
            // The inner handler must catch IllegalStateException before the outer handler
            editor.method("withOuterCatch", "()I")
                    .on(InstructionMatch.staticCall(hookOwner, "fail", "()I"))
                    .wrapTryCatch("java/lang/IllegalStateException", (insn, code) -> code.emitOriginal(insn),
                            handler -> handler.pop().pushInt(77).ireturn());
            editor.method("liftSource", "()I")
                    .between(InstructionMatch.opcode(Op.BIPUSH), InstructionMatch.staticFieldWrite(fixtureOwner, "sink",
                                    Descriptor.INT))
                    .liftTo(lifted, true);
            editor.addMethodIfCaptured(lifted, "replayed", "()I", Access.PUBLIC | Access.STATIC,
                    code -> code.emitCapture(lifted).getStatic(fixtureOwner, "sink", Descriptor.INT).ireturn());
        });

        byte[] out = plan.apply(input);
        assertThat(CF.verify(out)).isEmpty();
        Class<?> cls = MethodHandles.lookup().defineHiddenClass(out, true).lookupClass();
        assertThat(cls.getMethod("wideDelegate", long.class, double.class, int.class)
                        .invoke(null, 10L, 5.0, 2)).isEqualTo(17L);
        assertThat(cls.getMethod("guardTarget", int.class).invoke(null, 0)).isEqualTo(99);
        assertThat(cls.getMethod("guardTarget", int.class).invoke(null, 4)).isEqualTo(4);
        assertThat(cls.getMethod("returnMap", int.class).invoke(null, 5)).isEqualTo(15);
        assertThat(cls.getMethod("withOuterCatch").invoke(null)).isEqualTo(77);
        assertThat(cls.getMethod("replayed").invoke(null)).isEqualTo(7);
    }

    @Test
    void noOpReturnsExactInputIdentityAndFusionMatchesUnfused() throws Throwable {
        byte[] input = buildFixture();
        TransformPlan noop = TransformPlan.build(editor -> editor.methodsNamed("nonExistentMethod").makeSynchronized());
        assertThat(noop.apply(input)).isSameAs(input);
        assertThat(new TransformEngine(CF, (_, _) -> "java/lang/Object", TransformEngine.Mode.ASM).apply(noop.unwrap(),
                input)).isSameAs(input);

        List<CompiledPlan> chain = List.of(TransformPlan.build(e -> e.field("secret").makePublic()).unwrap(),
                TransformPlan.build(e -> e.method("flagValue", "()I")
                        .on(InstructionMatch.opcode(Op.ICONST_0))
                        .replaceWithOp(Op.ICONST_1))
                        .unwrap(),
                TransformPlan.build(e -> e.method("returnMap", "(I)I")
                        .mapReturnValue(TransformDifferentialTest.class.getName().replace('.', '/'), "bump", "(I)I"))
                        .unwrap(),
                TransformPlan.build(e -> e.method("greeting", "()Ljava/lang/String;")
                        .replaceStringConstant("hello", "fused"))
                        .unwrap());
        TransformEngine engine = new TransformEngine(CF, (_, _) -> "java/lang/Object", TransformEngine.Mode.AUTO);
        byte[] fused = engine.applyFused(chain, input);
        byte[] unfused = input;
        for (CompiledPlan p : chain) {
            unfused = engine.apply(p, unfused);
        }
        assertThat(CF.verify(fused)).isEmpty();
        Class<?> cfCls = MethodHandles.lookup().defineHiddenClass(fused, true).lookupClass();
        Class<?> cuCls = MethodHandles.lookup().defineHiddenClass(unfused, true).lookupClass();
        assertThat(cfCls.getMethod("flagValue").invoke(null)).isEqualTo(cuCls.getMethod("flagValue").invoke(null));
        assertThat(cfCls.getMethod("returnMap", int.class).invoke(null, 3)).isEqualTo(cuCls.getMethod("returnMap",
                        int.class)
                        .invoke(null, 3));
        assertThat(cfCls.getMethod("greeting").invoke(null)).isEqualTo("fused");
    }

}
