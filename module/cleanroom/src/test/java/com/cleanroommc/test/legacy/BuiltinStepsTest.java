/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.legacy;

import com.cleanroommc.cleanroom.bedrock.legacy.ModApiStep;
import com.cleanroommc.cleanroom.bedrock.legacy.RenameStep;
import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptors;
import com.cleanroommc.cleanroom.boot.bedrock.Source;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScans;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScans.Target;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.util.TraceClassVisitor;

import net.minecraftforge.fml.common.asm.transformers.AccessTransformer;
import net.minecraftforge.fml.common.asm.transformers.FieldRedirectTransformer;
import net.minecraftforge.fml.common.asm.transformers.ModAPITransformer;
import net.minecraftforge.fml.common.discovery.ASMDataTable;
import net.minecraftforge.fml.common.discovery.ModCandidate;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.cleanroommc.test.TestZips.bytes;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The game loader's built-in byte steps produce what Forge's legacy transformers produce, in one pass.
 */
public class BuiltinStepsTest {

    private static final String STACK = "net/minecraft/item/ItemStack";
    private static final String UNREDIRECTED = "net/minecraft/item/ItemOther";

    @TempDir Path dir;

    /**
     * A stand-in for {@code ItemStack}: a private class with an item holder field, its getter, the getter's bypass
     * and a private method called through INVOKESPECIAL.
     */
    private static byte[] stack(String name) {
        String item = "Lnet/minecraft/item/Item;";
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_SUPER, name, null, "java/lang/Object", null);
        writer.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "item", item, null, null).visitEnd();
        for (String getter : List.of("getItem", "getItemRaw")) {
            MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC, getter, "()" + item, null, null);
            method.visitCode();
            method.visitVarInsn(Opcodes.ALOAD, 0);
            method.visitFieldInsn(Opcodes.GETFIELD, name, "item", item);
            method.visitInsn(Opcodes.ARETURN);
            method.visitMaxs(0, 0);
            method.visitEnd();
        }
        for (String descriptor : List.of("()V", "(I)V")) {
            MethodVisitor hidden = writer.visitMethod(Opcodes.ACC_PRIVATE, "hidden", descriptor, null, null);
            hidden.visitCode();
            hidden.visitInsn(Opcodes.RETURN);
            hidden.visitMaxs(0, 0);
            hidden.visitEnd();
        }
        MethodVisitor use = writer.visitMethod(Opcodes.ACC_PUBLIC, "use", "(I)" + item, null, null);
        use.visitCode();
        use.visitVarInsn(Opcodes.ALOAD, 0);
        use.visitMethodInsn(Opcodes.INVOKESPECIAL, name, "hidden", "()V", false);
        use.visitVarInsn(Opcodes.ALOAD, 0);
        use.visitVarInsn(Opcodes.ILOAD, 1);
        use.visitMethodInsn(Opcodes.INVOKESPECIAL, name, "hidden", "(I)V", false);
        use.visitVarInsn(Opcodes.ALOAD, 0);
        use.visitFieldInsn(Opcodes.GETFIELD, name, "item", item);
        use.visitInsn(Opcodes.ARETURN);
        use.visitMaxs(0, 0);
        use.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static String text(byte[] bytes) {
        StringWriter out = new StringWriter();
        new ClassReader(bytes).accept(new TraceClassVisitor(new PrintWriter(out)), 0);
        return out.toString();
    }

    private static SourceScan scan(Map<String, String> manifest) {
        return SourceScans.of(new Source(Path.of("mod.jar"), Source.Origin.MOD), manifest);
    }

    @Test
    void accessRulesOpenOnlyTheSelectedOverload() throws IOException {
        AccessTransformer at = rules("""
                                     public net.minecraft.item.ItemOther
                                     public-f net.minecraft.item.ItemOther item
                                     protected net.minecraft.item.ItemOther hidden()V
                                     """);
        RenameStep step = new RenameStep(true, List.of(at));
        byte[] bytes = stack(UNREDIRECTED);

        assertThat(step.handles(new Target(UNREDIRECTED, null))).isTrue();
        String out = text(step.transform(UNREDIRECTED, bytes));
        assertThat(out).contains("public class net/minecraft/item/ItemOther", "public Lnet/minecraft/item/Item; item",
                "protected hidden()V", "INVOKEVIRTUAL net/minecraft/item/ItemOther.hidden ()V", "private hidden(I)V",
                "INVOKESPECIAL net/minecraft/item/ItemOther.hidden (I)V");
    }

    @Test
    void wildcardPreservesConstructorAndSuperCalls() throws IOException {
        String name = Child.class.getName();
        String owner = name.replace('.', '/');
        AccessTransformer at = rules("public " + name + "\nprotected " + name + " *()");
        String out = text(at.transform("a", name, bytes(Child.class)));
        assertThat(out).contains("public final static INNERCLASS " + owner, "protected <init>()V",
                "protected <init>(I)V", "INVOKESPECIAL " + owner + ".<init> (I)V",
                "public toString()Ljava/lang/String;", "INVOKESPECIAL java/lang/Object.toString ()Ljava/lang/String;");
    }

    @Test
    void redirectMatchesTheLegacyTransformer() {
        FieldRedirectTransformer redirect = new FieldRedirectTransformer("net.minecraft.item.ItemStack",
                "Lnet/minecraft/item/Item;", "getItemRaw") { };
        RenameStep step = new RenameStep(true, List.of());
        byte[] bytes = stack(STACK);

        String out = text(step.transform(STACK, bytes));
        assertThat(out).isEqualTo(text(redirect.transform("net.minecraft.item.ItemStack",
                "net.minecraft.item.ItemStack", bytes)));
        assertThat(out).contains("INVOKEVIRTUAL net/minecraft/item/ItemStack.getItem ()Lnet/minecraft/item/Item;");
    }

    @Test
    void modApiSkipsModsWithAModJsonAndEmptyTables() {
        SourceScan forge = scan(Map.of());
        SourceScan cleanroom = SourceScans.of(forge.source(), Map.of(), Map.of(Facets.PRE_BEDROCK_MOD, true));
        SourceScan declared = SourceScans.of(forge.source(), Map.of(), Map.of(Facets.MOD, ModDescriptors.parse(
                                "{\"id\": \"declared\", \"version\": \"1\"}".getBytes(StandardCharsets.UTF_8),
                                "mod.json", "test", new ArrayList<>())));
        ModApiStep empty = new ModApiStep(new ModAPITransformer(), new ASMDataTable());
        assertThat(empty.handles(new Target("mod/OptionalUser", forge))).isFalse();

        ASMDataTable table = new ASMDataTable();
        table.addASMData(new ModCandidate(null, null, null), "net.minecraftforge.fml.common.Optional$Interface",
                "mod.OptionalUser", null, null);
        ModApiStep step = new ModApiStep(new ModAPITransformer(), table);
        assertThat(step.handles(new Target("mod/OptionalUser", forge))).isTrue();
        assertThat(step.handles(new Target("mod/OptionalUser$class", forge))).isTrue();
        assertThat(step.handles(new Target("mod/OptionalUser", null))).isTrue();
        assertThat(step.handles(new Target("mod/OptionalUser", cleanroom))).isTrue();
        assertThat(step.handles(new Target("mod/OptionalUser", declared))).isFalse();
        assertThat(step.handles(new Target("mod/Other", forge))).isFalse();
    }

    private AccessTransformer rules(String text) throws IOException {
        Path file = Files.writeString(dir.resolve("test_at.cfg"), text);
        return new AccessTransformer(file.toString()) { };
    }

    private static final class Child {

        private Child() {
            this(0);
        }

        private Child(int value) { }

        @Override
        public String toString() {
            return super.toString();
        }

    }

}
