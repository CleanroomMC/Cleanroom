/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.boot;

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.transform.ByteTransformer;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.cleanroom.boot.transform.ClassTransformer;
import com.cleanroommc.test.strata.BedrockTest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.spongepowered.asm.mixin.throwables.MixinError;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static com.cleanroommc.test.TestZips.zip;
import static org.assertj.core.api.Assertions.assertThat;

public class LoadAheadTest {

    @TempDir Path dir;

    private Path game;

    private static byte[] type(String name, ClassDesc parent, ClassDesc... interfaces) {
        return ClassFile.of()
                .build(ClassDesc.ofInternalName(name),
                        builder -> builder.withSuperclass(parent).withInterfaceSymbols(interfaces));
    }

    private static void awaitLoaded(GameLoader loader, String name) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!loader.isClassLoaded(name)) {
            assertThat(System.nanoTime()).as("%s loads ahead", name).isLessThan(deadline);
            Thread.sleep(5);
        }
    }

    private static ByteTransformer step(String id) {
        return step(id, _ -> { });
    }

    private static ByteTransformer step(String id, Consumer<String> transforming) {
        return new ByteTransformer() {

            public String id() {
                return id;
            }

            public boolean handles(ClassTarget target) {
                return true;
            }

            public byte[] transform(String className, byte[] bytes) {
                transforming.accept(className);
                return bytes;
            }

        };
    }

    @BeforeEach
    void build() throws IOException {
        // Off by default on one core
        System.setProperty("cleanroom.loader.ahead", "true");
        Map<String, byte[]> classes = new HashMap<>();
        for (String name : List.of("game/A", "game/B", "game/C")) {
            classes.put(name + ".class", type(name, ConstantDescs.CD_Object));
        }
        classes.put("game/Target.class", ClassFile.of()
                        .build(ClassDesc.of("game.Target"),
                                builder -> builder.withFlags(ClassFile.ACC_INTERFACE | ClassFile.ACC_ABSTRACT)));
        classes.put("game/Parent.class", type("game/Parent", ConstantDescs.CD_Object, ClassDesc.of("game.Target")));
        classes.put("game/Child.class", type("game/Child", ClassDesc.of("game.Parent")));
        game = Files.write(dir.resolve("game.jar"), zip(classes));
    }

    @AfterEach
    void properties() {
        System.clearProperty("cleanroom.loader.ahead");
    }

    @Test
    void classesLoadAheadNoEarlierThanTheirPass() throws Exception {
        GameLoader first = launch();
        first.pass(0);
        first.loadClass("game.A");
        first.pass(1);
        first.loadClass("game.B");
        first.persist(true);

        GameLoader second = launch();
        second.pass(0);
        awaitLoaded(second, "game.A");
        assertThat(second.isClassLoaded("game.B")).isFalse();
        second.pass(1);
        awaitLoaded(second, "game.B");
        assertThat(second.isClassLoaded("game.C")).isFalse();
    }

    @Test
    void classesLoadAheadNoEarlierThanTheirSteps() throws Exception {
        ClassTransformer classStep = new ClassTransformer() {

            @Override
            public String id() {
                return "class-step";
            }

            @Override
            public boolean handles(ClassTarget target) {
                return true;
            }

        };
        GameLoader first = launch();
        first.pass(0);
        first.loadClass("game.A");
        first.register(step("a"), ByteTransformer.Band.AFTER_MIXIN, 0);
        first.loadClass("game.B");
        first.register(classStep);
        first.loadClass("game.C");
        first.persist(true);

        GameLoader second = launch();
        second.pass(0);
        awaitLoaded(second, "game.A");
        assertThat(second.isClassLoaded("game.B")).isFalse();
        second.register(step("a"), ByteTransformer.Band.AFTER_MIXIN, 0);
        awaitLoaded(second, "game.B");
        assertThat(second.isClassLoaded("game.C")).isFalse();
        second.register(classStep);
        awaitLoaded(second, "game.C");
    }

    @Test
    void classesLoadAheadNoEarlierThanTheirMixins() throws Exception {
        GameLoader first = launch();
        first.pass(0);
        first.loadClass("game.A");
        first.mixinsQueued();
        first.loadClass("game.B");
        first.mixinsQueued();
        first.loadClass("game.C");
        first.persist(true);

        GameLoader second = launch();
        second.pass(0);
        awaitLoaded(second, "game.A");
        assertThat(second.isClassLoaded("game.B")).isFalse();
        second.mixinsQueued();
        awaitLoaded(second, "game.B");
        assertThat(second.isClassLoaded("game.C")).isFalse();
        second.mixinsQueued();
        awaitLoaded(second, "game.C");
    }

    @Test
    void aMixinTargetThatLoadedTooEarlyNeverLoadsAhead() throws Exception {
        GameLoader first = launch();
        first.pass(0);
        first.loadClass("game.Child");
        first.loadClass("game.B");
        first.loadedTooEarly("game.Target");
        first.persist(true);

        for (int i = 0; i < 2; i++) {
            GameLoader later = launch();
            later.pass(0);
            awaitLoaded(later, "game.B");
            Thread.sleep(100);
            assertThat(later.isClassLoaded("game.Target")).isFalse();
            later.loadClass("game.Child");
            later.persist(true);
        }

        GameLoader last = launch();
        last.loadClass("game.Target");
        last.pass(0);
        awaitLoaded(last, "game.Child");
    }

    @Test
    void aClassMixinRefusesAheadLoadsForTheThreadThatNeedsIt() throws Exception {
        GameLoader first = launch();
        first.pass(0);
        first.loadClass("game.A");
        first.loadClass("game.B");
        first.persist(true);

        Thread needs = Thread.currentThread();
        CountDownLatch refused = new CountDownLatch(1);
        List<Throwable> uncaught = new CopyOnWriteArrayList<>();
        Thread.UncaughtExceptionHandler handler = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((_, e) -> uncaught.add(e));
        try {
            GameLoader second = launch();
            second.register(step("refusing", name -> {
                        if (name.equals("game/A") && Thread.currentThread() != needs) {
                            refused.countDown();
                            throw new MixinError("refused");
                        }
                    }),
                    ByteTransformer.Band.AFTER_MIXIN, 0);
            second.pass(0);
            assertThat(refused.await(10, TimeUnit.SECONDS)).isTrue();
            awaitLoaded(second, "game.B");
            Thread.sleep(100);
            assertThat(second.loadClass("game.A").getName()).isEqualTo("game.A");
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(handler);
        }
        assertThat(uncaught).isEmpty();
    }

    private GameLoader launch() {
        return BedrockTest.loader(dir, game);
    }

}
