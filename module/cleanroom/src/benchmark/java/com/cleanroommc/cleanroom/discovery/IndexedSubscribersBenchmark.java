/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.discovery;

import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.boot.bedrock.CodeIndex;
import com.cleanroommc.cleanroom.boot.bedrock.IndexPart;
import com.cleanroommc.cleanroom.event.Event.Subscribe;
import com.cleanroommc.cleanroom.event.internal.Route;
import com.cleanroommc.cleanroom.event.internal.Subscribers;
import com.cleanroommc.cleanroom.mod.ModLoading;
import zone.rong.imaginebreaker.Index;

import com.google.common.io.MoreFiles;
import com.google.common.io.RecursiveDeleteOption;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.eventhandler.Event;
import net.minecraftforge.fml.common.eventhandler.EventBus;
import net.minecraftforge.fml.common.eventhandler.GenericEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

import java.io.IOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.ClassFile;
import java.lang.classfile.MethodSignature;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.classfile.attribute.SignatureAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Registers 200 fresh classes of static listeners as mod discovery does, with Forge's or Cleanroom's annotation.
 * {@code reflective} scans each class through {@link EventBus#register(Object)} and {@link Subscribers#scan},
 * {@code indexed} reads the code index and binds by name and descriptor.
 * Each class has one plain and one generic subscriber, as DJ2's average does, and 8 private helpers whose parameters
 * name classes nothing else loads. Neither path spins a lambda here, since the classes sit in their own loader.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.SingleShotTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 10)
@Measurement(iterations = 20)
@Fork(3)
public class IndexedSubscribersBenchmark {

    private static final int CLASSES = 200;
    private static final int HELPERS = 8;
    private static final String PACKAGE = "bench/subscribers/";

    private final Map<String, byte[]> bytes = new HashMap<>();

    @Param({ "reflective", "indexed" }) public String path;
    @Param({ "forge", "native" }) public String kind;
    private CodeIndex code;
    private Path dir;
    private ModContainer owner;
    private ClassLoader loader;
    private EventBus bus;

    private static String helper(int type, int index) {
        return PACKAGE + "Helper" + type + "_" + index;
    }

    private static byte[] subscriber(String name, int index, Class<?> annotation) {
        ClassDesc plain = ClassDesc.of(Plain.class.getName());
        ClassDesc typed = ClassDesc.of(Typed.class.getName());
        Annotation subscribe = Annotation.of(annotation.describeConstable().orElseThrow());
        return ClassFile.of().build(ClassDesc.ofInternalName(name), builder -> {
            builder.withMethod("onPlain", MethodTypeDesc.of(ConstantDescs.CD_void, plain),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                    method -> method.with(RuntimeVisibleAnnotationsAttribute.of(subscribe))
                            .withCode(code -> code.return_()));
            builder.withMethod("onTyped", MethodTypeDesc.of(ConstantDescs.CD_void, typed),
                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC,
                    method -> method.with(RuntimeVisibleAnnotationsAttribute.of(subscribe))
                            .with(SignatureAttribute.of(MethodSignature.parseFrom("(L" + Typed.class
                                                    .getName()
                                                    .replace('.', '/')
                                            + "<Ljava/lang/String;>;)V")))
                            .withCode(code -> code.return_()));
            for (int j = 0; j < HELPERS; j++) {
                builder.withMethod("helper" + j, MethodTypeDesc.of(ConstantDescs.CD_void,
                                ClassDesc.ofInternalName(helper(index, j))),
                        ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC,
                        method -> method.withCode(code -> code.return_()));
            }
        });
    }

    private static void install(List<Subscribers.Method> methods) {
        Route.install(methods.stream().map(Subscribers.Method::entry).toList());
    }

    @Setup(Level.Trial)
    public void setUp() throws Throwable {
        dir = Files.createTempDirectory("indexed-subscribers");
        Map<String, byte[]> subscribers = new HashMap<>();
        for (int i = 0; i < CLASSES; i++) {
            String name = PACKAGE + "Subscriber" + i;
            byte[] type = subscriber(name, i, kind.equals("forge") ? SubscribeEvent.class : Subscribe.class);
            bytes.put(name, type);
            subscribers.put(name, type);
            Files.createDirectories(dir.resolve(PACKAGE));
            Files.write(dir.resolve(name + ".class"), type);
            for (int j = 0; j < HELPERS; j++) {
                String helper = helper(i, j);
                bytes.put(helper, ClassFile.of().build(ClassDesc.ofInternalName(helper), _ -> { }));
            }
        }
        code = (CodeIndex) Index.get()
                .trustedLookup()
                .findStatic(CodeIndex.class, "of", MethodType.methodType(CodeIndex.class, Set.class, Map.class))
                .invoke(EnumSet.of(IndexPart.MEMBERS, IndexPart.ANNOTATIONS, IndexPart.TYPE_ANNOTATIONS,
                                IndexPart.NEST),
                        subscribers);
        owner = ModLoading.minecraft();
    }

    @Setup(Level.Invocation)
    public void fresh() {
        loader = new ClassLoader(IndexedSubscribersBenchmark.class.getClassLoader()) {

            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                byte[] type = bytes.get(name.replace('.', '/'));
                if (type == null) {
                    throw new ClassNotFoundException(name);
                }
                return defineClass(name, type, 0, type.length);
            }

        };
        bus = new EventBus();
    }

    @TearDown(Level.Trial)
    public void tearDown() throws IOException {
        MoreFiles.deleteRecursively(dir, RecursiveDeleteOption.ALLOW_INSECURE);
    }

    @Benchmark
    public void register() throws Throwable {
        for (int i = 0; i < CLASSES; i++) {
            String name = PACKAGE + "Subscriber" + i;
            if (path.equals("indexed")) {
                ClassInfo info = code.info(name);
                Class<?> target = Class.forName(name.replace('/', '.'), false, loader);
                MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(target, MethodHandles.lookup());
                List<Subscribers.Indexed> methods = IndexedSubscribers.read(lookup, target, info);
                if (kind.equals("forge")) {
                    bus.registerIndexed(lookup, target, methods);
                } else {
                    install(Subscribers.indexed(bus.space(), lookup, target, methods, owner));
                }
            } else {
                Class<?> target = Class.forName(name.replace('/', '.'), false, loader);
                MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(target, MethodHandles.lookup());
                if (kind.equals("forge")) {
                    bus.register(target);
                }
                // Both kinds are looked for in every class without the index
                install(Subscribers.scan(bus.space(), lookup, target, owner));
            }
        }
    }

    public static class Plain extends Event { }

    public static class Typed<T> extends GenericEvent<T> {

        public Typed(Class<T> type) {
            super(type);
        }

    }

}
