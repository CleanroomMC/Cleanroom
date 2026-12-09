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

import com.cleanroommc.cleanroom.boot.transform.ByteTransformer;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.test.strata.BedrockTest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static com.cleanroommc.test.TestZips.zip;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

class TransformsTest {

    private static final String WAITING = """
                                          "ahead" #41 [4101] daemon prio=5 os_prio=0 cpu=1.00ms waiting on condition
                                             java.lang.Thread.State: RUNNABLE
                                          \tat game.Coremod.transform(Coremod.java:5)
                                          \t- waiting on the Class initialization monitor for game.Helper""";
    private static final String RUNNING = """
                                          "game" #4 [4100] prio=5 os_prio=0 cpu=2.00ms runnable
                                             java.lang.Thread.State: RUNNABLE
                                          \tat game.Main.run(Main.java:9)""";

    @TempDir Path dir;

    private Path game;

    private static ByteTransformer step(String id) {
        return new ByteTransformer() {

            @Override
            public String id() {
                return id;
            }

            @Override
            public boolean handles(ClassTarget target) {
                return false;
            }

            @Override
            public byte[] transform(String className, byte[] bytes) {
                return bytes;
            }

        };
    }

    private static Stream<Arguments> dumps() {
        return Stream.of(argumentSet("another thread follows",
                        "Full thread dump\n\n" + WAITING + "\n\n" + RUNNING + "\n\n"),
                argumentSet("no blank line follows",
                        RUNNING + "\n\n" + WAITING + "\n\tat game.Main.run(Main.java:9)\n"),
                argumentSet("no line break follows", RUNNING + "\n\n" + WAITING));
    }

    @BeforeEach
    void build() throws IOException {
        // Off by default on one core
        System.setProperty("cleanroom.loader.ahead", "true");
        game = Files.write(dir.resolve("game.jar"), zip(Map.of("game/A.class", ClassFile.of()
                                .build(ClassDesc.of("game.A"), _ -> { }),
                        "game/B.class", ClassFile.of().build(ClassDesc.of("game.B"), _ -> { }))));
    }

    @AfterEach
    void properties() {
        System.clearProperty("cleanroom.loader.ahead");
    }

    @ParameterizedTest
    @MethodSource("dumps")
    void aThreadDumpNamesTheAwaitedInitializer(String dump) {
        assertThat(Transforms.awaitedInitializer(dump, 41)).isEqualTo("game.Helper");
    }

    @Test
    void aThreadThatWaitsForNoInitializerIgnoresTheNextOneThatDoes() {
        String dump = RUNNING + "\n\n" + WAITING + "\n\n";
        assertThat(Transforms.awaitedInitializer(dump, 4)).isNull();
        assertThat(Transforms.awaitedInitializer(dump, 1)).isNull();
        assertThat(Transforms.awaitedInitializer(RUNNING, 4)).isNull();
    }

    /**
     * The thread reads the epoch, the first pass starts, and then the thread records its class.
     */
    @Test
    void aClassDefinedAsTheFirstPassStartsHoldsUpNoLaterPass() throws Exception {
        GameLoader first = launch();
        Transforms transforms = new Transforms(first, ClassFile.of(), first.index(), dir);
        transforms.register(step("a"), ByteTransformer.Band.AFTER_MIXIN, 0);
        transforms.register(step("b"), ByteTransformer.Band.AFTER_MIXIN, 0);
        int early = transforms.epoch();
        transforms.pass(0);
        assertThat(transforms.epoch()).isZero();
        transforms.mixinsQueued();
        transforms.pass(0);
        assertThat(transforms.epoch()).isEqualTo(1);

        LoadAhead ahead = LoadAhead.open(first);
        ahead.pass(0, 0);
        ahead.defined("game/A", early);
        ahead.pass(1, 0);
        ahead.defined("game/B", 0);
        ahead.finish(true);

        GameLoader second = launch();
        second.pass(0);
        second.pass(1);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!second.isClassLoaded("game.B")) {
            assertThat(System.nanoTime()).as("game.B loads ahead").isLessThan(deadline);
            Thread.sleep(5);
        }
        assertThat(second.isClassLoaded("game.A")).isFalse();
    }

    private GameLoader launch() {
        return BedrockTest.loader(dir, game);
    }

}
