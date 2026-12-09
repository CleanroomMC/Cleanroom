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

import com.cleanroommc.cleanroom.boot.args.LaunchContext;
import com.cleanroommc.cleanroom.boot.bedrock.Bedrock;
import com.cleanroommc.cleanroom.boot.bedrock.DeclaredPrimer;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.PrimerOrder;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.PrimerOrder.Stage;
import com.cleanroommc.cleanroom.boot.primer.Primer;
import com.cleanroommc.cleanroom.boot.primer.StartContext;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.cleanroommc.test.TestZips.zip;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

class PrimersTest {

    private static final String A = "com.a.LoadingPlugin";
    private static final String B = "com.b.LoadingPlugin";
    private static final String C = "com.c.LoadingPlugin";
    private static final String STARTED = "test.primer.started";

    @TempDir Path dir;

    private static DeclaredPrimer legacy(String id, List<String> after, List<String> coremodsBefore,
            List<String> coremodsAfter) {
        return new DeclaredPrimer(id, "com/" + id + "/Primer", new PrimerOrder(Stage.LEGACY, List.of(), after,
                        coremodsBefore, coremodsAfter));
    }

    private static List<String> steps(String... plugins) {
        return new ArrayList<>(Arrays.asList(plugins));
    }

    private static Primers primers(List<DeclaredPrimer> early, List<DeclaredPrimer> late,
            Map<String, Primer> instances) {
        return new Primers(null, LaunchContext.parse(), List.of(early, List.of(), late), instances);
    }

    @Test
    void anchorsPlaceAfterTheLastAndBeforeTheFirst() {
        List<DeclaredPrimer.Placed> placed = DeclaredPrimer.place(List.of(legacy("after", List.of(), List.of(), List.of(
                                        A, B)),
                        legacy("before", List.of(), List.of(B, C), List.of()), legacy("absent", List.of(),
                                List.of("com.gone.Plugin"), List.of())),
                steps(A, null, B, C));

        assertThat(placed)
                .extracting(p -> p.primer().id(), DeclaredPrimer.Placed::position, DeclaredPrimer.Placed::slot)
                .containsExactly(tuple("absent", 0, 0), tuple("before", 2, 2), tuple("after", 3, 2));
    }

    @Test
    void cancellationFollowsTheStage() {
        DeclaredPrimer early = new DeclaredPrimer("early", "com/early/Primer", PrimerOrder.DEFAULT);
        DeclaredPrimer late = new DeclaredPrimer("late", "com/late/Primer", new PrimerOrder(Stage.LATE, List.of(),
                        List.of(), List.of(), List.of()));
        Primers primers = primers(List.of(early), List.of(late), Map.of("early",
                        context -> context.cancelCoremod(A.replace('.', '/')), "late",
                        context -> context.cancelCoremod(C)));

        primers.start(Stage.EARLY);
        primers.injecting(B);

        assertThat(primers.cancelledBy(A)).isEqualTo("early");
        assertThatThrownBy(() -> primers.cancel("early", B)).hasMessageContaining("already ran");
        assertThatThrownBy(() -> primers.cancel("early",
                "net/minecraftforge/fml/relauncher/FMLCorePlugin")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> primers.start(Stage.LATE)).hasMessageContaining("can't cancel " + C);
    }

    @Test
    void aScannedModsPrimerIsConstructedOnTheGameLoaderAndStarts() throws Exception {
        ClassDesc primer = ClassDesc.of("com.example.Primer");
        ClassDesc descriptor = ClassDesc.of(ModDescriptor.class.getName());
        byte[] type = ClassFile.of()
                .build(primer,
                        builder -> builder
                                .withFlags(ClassFile.ACC_PUBLIC)
                                .withInterfaceSymbols(ClassDesc.of(Primer.class.getName()))
                                .withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC,
                                        code -> code.aload(0)
                                                .invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME,
                                                        ConstantDescs.MTD_void)
                                                .return_())
                                .withMethodBody("start", MethodTypeDesc.of(ConstantDescs.CD_void,
                                                ClassDesc.of(StartContext.class.getName())),
                                        ClassFile.ACC_PUBLIC, code -> code.ldc(STARTED)
                                                .aload(1)
                                                .invokeinterface(ClassDesc.of(StartContext.class.getName()),
                                                        "descriptor", MethodTypeDesc.of(descriptor))
                                                .invokevirtual(descriptor, "id",
                                                        MethodTypeDesc.of(ConstantDescs.CD_String))
                                                .invokestatic(ClassDesc.of("java.lang.System"), "setProperty",
                                                        MethodTypeDesc.of(ConstantDescs.CD_String,
                                                                ConstantDescs.CD_String,
                                                                ConstantDescs.CD_String))
                                                .pop()
                                                .return_()));
        Path mods = Files.createDirectory(dir.resolve("mods"));
        Files.write(mods.resolve("example.jar"), zip(Map.of(ModDescriptor.MOD_FILE,
                        "{\"id\":\"example\",\"version\":\"1\",\"primer\":{}}".getBytes(UTF_8),
                        "com/example/Primer.class", type)));
        LaunchContext launch = LaunchContext.parse("--gameDir", dir.toString());
        var index = Bedrock.scan(launch, List.of(), ScalaProvider::provide);
        var game = new GameLoader(index, dir, Set.of(), getClass().getClassLoader(), _ -> false);

        try {
            Primers primers = Primers.construct(game, launch, index.primers());
            assertThat(System.getProperty(STARTED)).isNull();
            primers.start(Stage.EARLY);
            assertThat(System.getProperty(STARTED)).isEqualTo("example");
            assertThat(game.loadClass("com.example.Primer").getClassLoader()).isSameAs(game);
        } finally {
            System.clearProperty(STARTED);
        }
    }

}
