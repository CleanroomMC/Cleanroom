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

import com.cleanroommc.cleanroom.boot.transform.internal.SurgicalPatcher;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformEngine;
import com.cleanroommc.cleanroom.boot.util.RawClassReader;

import org.junit.jupiter.api.Test;

import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.Instruction;
import java.lang.classfile.attribute.ConstantValueAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.FieldRefEntry;
import java.lang.classfile.constantpool.InterfaceMethodRefEntry;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.constantpool.StringEntry;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class PoolAndSearchTest {

    @Test
    void matchesClassFileModelAcrossCompiledCorpus() throws Exception {
        Path classesDir = Path.of(ClassTransformer.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertThat(classesDir).isDirectory();
        List<Path> classFiles;
        try (Stream<Path> walk = Files.walk(classesDir)) {
            classFiles = walk.filter(p -> p.toString().endsWith(".class")).limit(250).toList();
        }
        assertThat(classFiles.size()).isGreaterThanOrEqualTo(200);

        ClassFile cf = ClassFile.of();
        for (Path path : classFiles) {
            byte[] bytes = Files.readAllBytes(path);
            ClassModel model = cf.parse(bytes);
            ClassView view = ClassView.of(bytes);

            assertThat(view.majorVersion()).isEqualTo(model.majorVersion());
            assertThat(view.minorVersion()).isEqualTo(model.minorVersion());
            assertThat(view.flags()).isEqualTo(model.flags().flagsMask());
            assertThat(view.name()).isEqualTo(model.thisClass().asInternalName());
            assertThat(view.superName()).isEqualTo(model.superclass().map(ClassEntry::asInternalName).orElse(null));
            assertThat(view.interfaces()).containsExactlyElementsOf(model.interfaces()
                            .stream()
                            .map(ClassEntry::asInternalName)
                            .toList());
            assertThat(view.fields().size()).isEqualTo(model.fields().size());
            assertThat(view.methods().size()).isEqualTo(model.methods().size());

            Set<String> expectedClasses = new HashSet<>();
            Set<String> expectedStrings = new HashSet<>();
            Set<ConstantPoolView.MemberRef> expectedMethods = new HashSet<>();
            Set<ConstantPoolView.MemberRef> expectedFields = new HashSet<>();
            for (PoolEntry entry : model.constantPool()) {
                switch (entry) {
                    case ClassEntry ce -> expectedClasses.add(ce.asInternalName());
                    case StringEntry se -> expectedStrings.add(se.stringValue());
                    case MethodRefEntry mre ->
                            expectedMethods.add(new ConstantPoolView.MemberRef(mre.owner().asInternalName(),
                                    mre.name().stringValue(), mre.type().stringValue(), false));
                    case InterfaceMethodRefEntry imre ->
                            expectedMethods.add(new ConstantPoolView.MemberRef(imre.owner().asInternalName(),
                                    imre.name().stringValue(), imre.type().stringValue(), true));
                    case FieldRefEntry fre ->
                            expectedFields.add(new ConstantPoolView.MemberRef(fre.owner().asInternalName(),
                                    fre.name().stringValue(), fre.type().stringValue(), false));
                    default -> { }
                }
            }

            ConstantPoolView cp = view.constantPool();
            assertThat(new HashSet<>(cp.classNames())).isEqualTo(expectedClasses);
            assertThat(new HashSet<>(cp.stringLiterals())).isEqualTo(expectedStrings);
            assertThat(new HashSet<>(cp.methodRefs())).isEqualTo(expectedMethods);
            assertThat(new HashSet<>(cp.fieldRefs())).isEqualTo(expectedFields);

            Set<String> scanned = new HashSet<>();
            assertThat(RawClassReader.allClassEntriesMatch(bytes, n -> {
                scanned.add(n);
                return true;
            })).isTrue();
            assertThat(scanned).isEqualTo(expectedClasses);

            assertThat(PoolFilter.containsClass(view.name()).matches(bytes)).isTrue();
            assertThat(PoolFilter.containsUtf8("definitely/never/present/Needle_9xZ").matches(bytes)).isFalse();
            assertThat(PoolFilter.containsSubstring("never_present_9xZ").matches(bytes)).isFalse();

            if (!expectedStrings.isEmpty()) {
                String sample = expectedStrings.iterator().next();
                assertThat(PoolFilter.containsStringLiteral(sample).matches(bytes)).isTrue();
            }
            if (!expectedMethods.isEmpty()) {
                var mr = expectedMethods.iterator().next();
                assertThat(PoolFilter.containsMethodRef(mr.owner(), mr.name(), mr.descriptor())
                                .matches(bytes)).isTrue();
                assertThat(PoolFilter.containsMethodRef(mr.owner(), mr.name()).matches(bytes)).isTrue();
            }
            if (!expectedFields.isEmpty()) {
                var fr = expectedFields.iterator().next();
                assertThat(PoolFilter.containsFieldRef(fr.owner(), fr.name(), fr.descriptor()).matches(bytes)).isTrue();
            }

            // Verify CodeSearch instruction counts match ClassFile model
            for (int i = 0; i < model.methods().size(); i++) {
                var mm = model.methods().get(i);
                var mv = view.methods().get(i);
                if (mm.code().isPresent()) {
                    List<CodeElement> elements = mm.code().get().elementList();
                    long expectedInsns = elements.stream().filter(Instruction.class::isInstance).count();
                    assertThat(mv.hasCode()).isTrue();
                    assertThat(mv.code().instructions().size()).isEqualTo(expectedInsns);
                } else {
                    assertThat(mv.hasCode()).isFalse();
                    assertThat(mv.code().isEmpty()).isTrue();
                }
            }
        }
    }

    @Test
    void handlesWideLdcWSwitchesAndModifiedUtf8() {
        ClassFile cf = ClassFile.of();
        ClassDesc owner = ClassDesc.of("com.cleanroommc.cleanroom.boot.transform.AdvFixture");
        String unicode = "café\u0000日本語";
        byte[] bytes = cf.build(owner, cb -> {
            // Push >260 constants so later LDC becomes LDC_W
            cb.withMethodBody("big", MethodTypeDesc.of(ConstantDescs.CD_String, ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                    code -> {
                        for (int i = 0; i < 270; i++) {
                            code.ldc("pool_pad_" + i).pop();
                        }
                        code.iload(0);
                        var dflt = code.newLabel();
                        var c0 = code.newLabel();
                        var c1 = code.newLabel();
                        code.tableswitch(0, 1, dflt, List.of(java.lang.classfile.instruction.SwitchCase.of(0, c0),
                                        java.lang.classfile.instruction.SwitchCase.of(1, c1)));
                        code.labelBinding(c0).ldc(unicode).areturn();
                        code.labelBinding(c1).ldc("other").areturn();
                        code.labelBinding(dflt).ldc("dflt").areturn();
                    });
            cb.withMethodBody("wideIinc", MethodTypeDesc.of(ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code.iconst_1()
                            .istore(300)
                            .iinc(300, 300)
                            .iload(300)
                            .ireturn());
            cb.withMethodBody("lookup", MethodTypeDesc.of(ConstantDescs.CD_int, ConstantDescs.CD_int),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                    code -> {
                        var dflt = code.newLabel();
                        var c10 = code.newLabel();
                        var c1000 = code.newLabel();
                        code.iload(0)
                                .lookupswitch(dflt, List.of(java.lang.classfile.instruction.SwitchCase.of(10, c10),
                                                java.lang.classfile.instruction.SwitchCase.of(1000, c1000)));
                        code.labelBinding(c10).iconst_1().ireturn();
                        code.labelBinding(c1000).iconst_2().ireturn();
                        code.labelBinding(dflt).iconst_0().ireturn();
                    });
        });

        ClassView view = ClassView.of(bytes);
        assertThat(view.constantPool().entryCount()).isGreaterThan(255);
        assertThat(view.constantPool().containsString(unicode)).isTrue();
        assertThat(PoolFilter.containsStringLiteral(unicode).matches(bytes)).isTrue();
        assertThat(view.findMethod("big", "(I)Ljava/lang/String;").code().containsString(unicode)).isTrue();
        assertThat(view.findMethod("big", "(I)Ljava/lang/String;")
                        .code()
                        .contains(InstructionMatch.opcode(Op.TABLESWITCH))).isTrue();
        assertThat(view.findMethod("lookup", "(I)I")
                        .code()
                        .contains(InstructionMatch.opcode(Op.LOOKUPSWITCH))).isTrue();
        var wide = view.findMethod("wideIinc", "()I").code().findFirst(InstructionMatch.opcode(Op.IINC));
        assertThat(wide).isNotNull();
        assertThat(wide.varSlot()).isEqualTo(300);
        assertThat(wide.increment()).isEqualTo(300);
    }

    @Test
    void tier0DeclinesWhenUtf8IsSharedWithFieldAnnotationOrConstantValue() throws Throwable {
        ClassFile cf = ClassFile.of();
        String shared = "sharedToken";
        ClassDesc owner = ClassDesc.of("com.cleanroommc.cleanroom.boot.transform.SharedUtfFixture");
        ClassDesc ann = ClassDesc.of("java.lang.Deprecated");
        byte[] bytes = cf.build(owner, cb -> {
            cb.withField(shared, ConstantDescs.CD_String,
                    fb -> fb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL)
                            .with(ConstantValueAttribute.of(shared)));
            cb.with(RuntimeVisibleAnnotationsAttribute.of(Annotation.of(ann, AnnotationElement.ofString("since",
                            shared))));
            cb.withMethodBody("get", MethodTypeDesc.of(ConstantDescs.CD_String),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC, code -> code.ldc(shared).areturn());
        });

        TransformPlan plan = TransformPlan.build(editor -> editor.allMethods()
                .replaceStringConstant(shared, "patched"));
        assertThat(plan.unwrap().surgical).isTrue();
        // Tier-0 must decline safely because sharedToken is referenced by field name, ConstantValue, and annotation
        assertThat(SurgicalPatcher.tryApply(plan.unwrap(), bytes)).isSameAs(SurgicalPatcher.FALLBACK);

        // Full engine falls back to Tier-2 ASM and updates ONLY the LDC instruction
        byte[] out = new TransformEngine(cf, (_, _) -> "java/lang/Object", TransformEngine.Mode.AUTO).apply(
                plan.unwrap(), bytes);
        assertThat(cf.verify(out)).isEmpty();
        Class<?> cls = MethodHandles.lookup().defineHiddenClass(out, true).lookupClass();
        assertThat(cls.getMethod("get").invoke(null)).isEqualTo("patched");
        assertThat(cls.getField(shared).get(null)).isEqualTo(shared);
        assertThat(cls.getAnnotation(Deprecated.class).since()).isEqualTo(shared);
    }

}
