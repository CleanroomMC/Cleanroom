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

import com.cleanroommc.cleanroom.bedrock.LibraryLoader;
import com.cleanroommc.test.TestZips;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.File;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Future;
import java.util.function.BinaryOperator;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

public class LibraryLoaderTest {

    private static LibraryLoader loader;

    @BeforeAll
    static void build() throws Exception {
        List<Path> asm = Stream.of(System.getProperty("java.class.path").split(File.pathSeparator))
                .map(Path::of)
                .filter(path -> path.getFileName()
                        .toString()
                        .matches("(asm|asm-tree|slf4j-api|log4j-api|log4j-core|log4j-slf4j2-impl|guava|failureaccess|commons-lang3|imaginebreaker|vectra)-[0-9].*\\.jar"))
                .toList();
        loader = new LibraryLoader(asm, List.of(root(Main.class), root(LibraryLoaderTest.class)), Set.of(
                        "com/cleanroommc/cleanroom/boot", "com/cleanroommc/cleanroom/boot/util",
                        "com/cleanroommc/cleanroom/util"),
                Set.of());
    }

    private static Path root(Class<?> type) throws URISyntaxException {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
    }

    private static Class<?> type(String name) throws ClassNotFoundException {
        return Class.forName(name, true, loader);
    }

    @Test
    void asm5VisitorsReadRecordsSealedClassesAndNestMembers() throws Exception {
        Class<?> reader = Class.forName("org.objectweb.asm.ClassReader", true, loader);
        Method accept = reader.getMethod("accept", Class.forName("org.objectweb.asm.ClassVisitor", false, loader),
                int.class);
        Object visitor = Class.forName(Asm5Visitor.class.getName(), true, loader).getConstructor().newInstance();
        for (Class<?> type : List.of(LibraryLoaderTest.class, Sealed.class, Sample.class)) {
            accept.invoke(reader.getConstructor(byte[].class).newInstance((Object) TestZips.bytes(type)), visitor, 0);
        }
    }

    @Test
    void asm4VisitorsStillGetTheFourArgumentVisitMethodInsn() throws Exception {
        Class<?> visitor = Class.forName(Asm4MethodVisitor.class.getName(), true, loader);
        Object instance = visitor.getConstructor().newInstance();
        visitor.getMethod("visitMethodInsn", int.class, String.class, String.class, String.class, boolean.class)
                .invoke(instance, Opcodes.INVOKEVIRTUAL, "java/lang/String", "indexOf", "(I)I", false);
        assertThat(visitor.getField("seen").get(instance)).isEqualTo("java/lang/String.indexOf");
    }

    @Test
    void classWriterAsksTheHookFirst() throws Exception {
        Class<?> writer = Class.forName("org.objectweb.asm.ClassWriter", true, loader);
        Object instance = writer.getConstructor(int.class).newInstance(0);
        Method common = writer.getDeclaredMethod("getCommonSuperClass", String.class, String.class);
        common.setAccessible(true);
        Method set = Class.forName("com.cleanroommc.cleanroom.boot.Hooks", true, loader)
                .getMethod("commonSuperClass", BinaryOperator.class);

        set.invoke(null, (Object) null);
        assertThat(common.invoke(instance, "java/util/ArrayList",
                "java/util/LinkedList")).isEqualTo("java/util/AbstractList");
        set.invoke(null, (BinaryOperator<String>) (a, b) -> "from/Hook");
        assertThat(common.invoke(instance, "java/util/ArrayList", "java/util/LinkedList")).isEqualTo("from/Hook");
    }

    @Test
    void guava21ApiIsBack(@TempDir Path directory) throws Throwable {
        MethodHandles.Lookup lookup = MethodHandles.publicLookup();

        Class<?> charMatcher = type("com.google.common.base.CharMatcher");
        Object upperCase = charMatcher.getField("JAVA_UPPER_CASE").get(null);
        assertThat(charMatcher.getMethod("matches", char.class).invoke(upperCase, 'A')).isEqualTo(true);

        Object subtype = type("com.google.common.base.Predicates")
                .getMethod("assignableFrom", Class.class)
                .invoke(null, Number.class);
        assertThat(type("com.google.common.base.Predicate")
                        .getMethod("apply", Object.class)
                        .invoke(subtype, Integer.class)).isEqualTo(true);

        Class<?> mutableGraph = type("com.google.common.graph.MutableValueGraph");
        Object builder = type("com.google.common.graph.ValueGraphBuilder").getMethod("directed").invoke(null);
        Object graph = builder.getClass().getMethod("build").invoke(builder);
        mutableGraph.getMethod("putEdgeValue", Object.class, Object.class, Object.class).invoke(graph, "a", "b", "ab");
        MethodHandle edgeValue = lookup.findVirtual(type("com.google.common.graph.ValueGraph"), "edgeValue",
                MethodType.methodType(Object.class, Object.class, Object.class));
        assertThat(edgeValue.invoke(graph, "a", "b")).isEqualTo("ab");
        assertThatIllegalArgumentException().isThrownBy(() -> edgeValue.invoke(graph, "b", "a"));

        Class<?> futures = type("com.google.common.util.concurrent.Futures");
        Class<?> listenable = type("com.google.common.util.concurrent.ListenableFuture");
        Object done = futures.getMethod("immediateFuture", Object.class).invoke(null, "done");
        Object array = Array.newInstance(listenable, 1);
        Array.set(array, 0, done);
        Object combiner = futures.getMethod("whenAllSucceed", array.getClass()).invoke(null, array);
        MethodHandle call = lookup.findVirtual(combiner.getClass(), "call", MethodType.methodType(listenable,
                        Callable.class));
        Object combined = call.invoke(combiner, (Callable<String>) () -> "combined");
        assertThat(((Future<?>) combined).get()).isEqualTo("combined");

        Path child = Files.createFile(directory.resolve("child"));
        Object traverser = type("com.google.common.io.Files").getMethod("fileTreeTraverser").invoke(null);
        Object walked = type("com.google.common.collect.TreeTraverser")
                .getMethod("preOrderTraversal", Object.class)
                .invoke(traverser, directory.toFile());
        assertThat((Iterable<Object>) walked).containsExactly(directory.toFile(), child.toFile());
    }

    @Test
    void fieldUtilsWritesFinalFields() throws Exception {
        Class<?> fieldUtils = type("org.apache.commons.lang3.reflect.FieldUtils");
        Field field = Finals.class.getDeclaredField("value");
        fieldUtils.getMethod("removeFinalModifier", Field.class).invoke(null, field);
        Finals finals = new Finals();
        fieldUtils.getMethod("writeField", Field.class, Object.class, Object.class, boolean.class)
                .invoke(null, field, finals, "written", true);
        assertThat(finals.value()).isEqualTo("written");
    }

    private sealed interface Sealed permits Sample { }

    public static final class Finals {

        private final Object value = new Object();

        Object value() {
            return value;
        }

    }

    private record Sample(int value) implements Sealed { }

    // Mods written against ASM4 override this form, which ASM calls only for visitors below ASM5
    public static final class Asm4MethodVisitor extends MethodVisitor {

        public String seen;

        public Asm4MethodVisitor() {
            super(Opcodes.ASM4);
        }

        @Override
        @SuppressWarnings("deprecation")
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor) {
            seen = owner + "." + name;
        }

    }

    // Loaded through the library loader, whose ASM throws at these attributes for any visitor it left below ASM9
    public static final class Asm5Visitor extends ClassVisitor {

        public Asm5Visitor() {
            super(Opcodes.ASM5);
        }

    }

}
