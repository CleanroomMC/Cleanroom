/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.scala;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.TypePath;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;

import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * Works out how one class uses Scala. A class may show several kinds, see {@link ScalaRuntimes.Jar}.
 */
public final class ScalaScanner {

    /**
     * What a class that uses Scala, akka's Java API or Typesafe Config names somewhere in its constant pool
     */
    public static final Set<String> MENTIONS = Set.of("scala/", "akka/japi/", "com/typesafe/config/");

    private static final byte[] SCALA = "scala/".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] AKKA = "akka/japi/".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] CONFIG = "com/typesafe/config/".getBytes(StandardCharsets.US_ASCII);
    private static final String SCALA_SIGNATURE = "scala/reflect/ScalaSignature";
    // Present in the 2.13 standard library, which Scala 3 builds on, and absent from 2.11
    private static final String ITERABLE_ONCE = "scala/collection/IterableOnce";
    private static final String ARRAY_SEQ = "scala/collection/immutable/ArraySeq";

    private static final AnnotationVisitor ANNOTATION = new AnnotationVisitor(Opcodes.ASM9) {

        @Override
        public AnnotationVisitor visitAnnotation(String name, String descriptor) {
            return this;
        }

        @Override
        public AnnotationVisitor visitArray(String name) {
            return this;
        }

    };
    private static final FieldVisitor FIELD = new FieldVisitor(Opcodes.ASM9) {

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            return ANNOTATION;
        }

    };
    private static final MethodVisitor METHOD = new MethodVisitor(Opcodes.ASM9) {

        @Override
        public AnnotationVisitor visitAnnotationDefault() {
            return ANNOTATION;
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            return ANNOTATION;
        }

        @Override
        public AnnotationVisitor visitParameterAnnotation(int parameter, String descriptor, boolean visible) {
            return ANNOTATION;
        }

        @Override
        public AnnotationVisitor visitInsnAnnotation(int typeRef, TypePath typePath, String descriptor,
                boolean visible) {
            return ANNOTATION;
        }

    };
    // ClassRemapper only walks what its delegate visits, so this visits everything and keeps nothing
    private static final ClassVisitor EVERYTHING = new ClassVisitor(Opcodes.ASM9) {

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            return ANNOTATION;
        }

        @Override
        public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
            return FIELD;
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                String[] exceptions) {
            return METHOD;
        }

    };

    private boolean legacy;
    private boolean modern;
    private boolean linked;
    private boolean shim;
    private boolean config;

    private ScalaScanner() { }

    public static ScalaScanner scan(byte[] bytes, int length) {
        ScalaScanner scanner = new ScalaScanner();
        if (!mentionsScala(bytes, length)) {
            return scanner;
        }
        try {
            ClassVisitor visitor = new ClassRemapper(EVERYTHING, scanner.new Collector());
            new ClassReader(bytes, 0, length).accept(visitor, ClassReader.SKIP_FRAMES);
        } catch (RuntimeException ignored) {
            // Malformed classes are reported when they are loaded, if ever
        }
        return scanner;
    }

    /**
     * @return whether the class names Scala, akka's Java API or Typesafe Config anywhere.
     */
    static boolean mentionsScala(byte[] bytes, int length) {
        for (int i = 0; i < length; i++) {
            byte b = bytes[i];
            if (b == 's' && startsWith(bytes, length, i, SCALA)
                    || b == 'a' && startsWith(bytes, length, i, AKKA)
                    || b == 'c' && startsWith(bytes, length, i, CONFIG)) {
                return true;
            }
        }
        return false;
    }

    private static boolean startsWith(byte[] bytes, int length, int offset, byte[] prefix) {
        if (offset + prefix.length > length) {
            return false;
        }
        for (int i = 1; i < prefix.length; i++) {
            if (bytes[offset + i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    public boolean modern() {
        return modern;
    }

    public boolean legacy() {
        return legacy;
    }

    public boolean linked() {
        return linked;
    }

    public boolean shim() {
        return shim;
    }

    /**
     * Whether the class references Typesafe Config, which Forge used to ship alongside Scala.
     */
    public boolean config() {
        return config;
    }

    private final class Collector extends Remapper {

        @Override
        public String map(String internalName) {
            if (internalName.startsWith("scala/") || internalName.startsWith("akka/")) {
                if (SCALA_SIGNATURE.equals(internalName)) {
                    legacy = true;
                } else if (ITERABLE_ONCE.equals(internalName) || ARRAY_SEQ.equals(internalName)) {
                    modern = true;
                } else if (ScalaShims.SHIMS.containsKey(internalName)) {
                    shim = true;
                } else {
                    linked = true;
                }
            } else if (internalName.startsWith("com/typesafe/config/")) {
                config = true;
            }
            return internalName;
        }

        @Override
        public String mapMethodName(String owner, String name, String descriptor) {
            checkMember(owner, name, descriptor);
            return name;
        }

        @Override
        public String mapFieldName(String owner, String name, String descriptor) {
            checkMember(owner, name, descriptor);
            return name;
        }

        @Override
        public Object mapValue(Object value) {
            if (value instanceof String string && string.contains("Lscala/")) {
                linked = true;
            }
            return super.mapValue(value);
        }

        private void checkMember(String owner, String name, String descriptor) {
            if (ScalaShims.SHIMS.containsKey(owner) && !ScalaShims.allowsMember(owner, name, descriptor)) {
                linked = true;
            }
        }

    }

}
