/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility;

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.bedrock.Bedrock;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;
import com.cleanroommc.cleanroom.boot.transform.ClassEditor;
import com.cleanroommc.cleanroom.boot.transform.ClassTransformer;
import com.cleanroommc.cleanroom.boot.transform.TransformPlan;
import com.cleanroommc.cleanroom.config.CompatibilityConfig;
import com.cleanroommc.test.strata.BedrockTest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.reflect.AccessFlag;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatNoException;

public class CompatibilityRegistrationTest {

    private static final String BARKIFIER = "tschipp/barkifier/ItemBarkifiedLog";

    @TempDir Path dir;

    private static Path jar(Path path, String internalClass) throws Exception {
        byte[] bytes = ClassFile.of()
                .build(ClassDesc.ofInternalName(internalClass),
                        builder -> builder
                                .withFlags(ClassFile.ACC_PUBLIC)
                                .withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void, ClassFile.ACC_PUBLIC,
                                        code -> code
                                                .aload(0)
                                                .invokespecial(ConstantDescs.CD_Object, ConstantDescs.INIT_NAME,
                                                        ConstantDescs.MTD_void)
                                                .return_()));
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(path))) {
            out.putNextEntry(new JarEntry(internalClass + ".class"));
            out.write(bytes);
            out.closeEntry();
        }
        return path;
    }

    /**
     * Installs {@code entry} twice, because only a patch that went in makes the second one a duplicate.
     */
    private static void assertInstalls(GameLoader loader, String entry, String id) {
        PatchModules.install(loader, List.of(entry));
        assertThatIllegalStateException()
                .isThrownBy(() -> PatchModules.install(loader, List.of(entry)))
                .withMessageContaining(id);
    }

    private static void invoke(Method patch, ClassEditor editor) {
        try {
            patch.invoke(null, editor);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void everyClassTransformerIsIndexedWithPatchModule() throws Exception {
        Path root = Path.of(JavaCompatibilityModule.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String self = JavaCompatibilityModule.class.getName().replace('.', '/');
        String transformer = ClassTransformer.class.getName().replace('.', '/');
        String shim = CompatibilityTransformer.class.getName().replace('.', '/');
        String annotation = PatchModule.class.descriptorString();

        List<String> entries = PatchModules.readIndex();
        Set<String> indexed = new HashSet<>();
        Set<String> ids = new HashSet<>();
        for (String line : entries) {
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\t", -1);
            assertThat(parts).hasSize(5);
            int method = parts[0].indexOf('#');
            String className = method < 0 ? parts[0] : parts[0].substring(0, method);
            String config = parts[1];
            indexed.add(className.replace('.', '/'));
            if (!config.isEmpty()) {
                assertThat(CompatibilityConfig.Mods.class.getField(config).getType()).isSameAs(boolean.class);
            }
            Class<?> loaded = Class.forName(className, false, JavaCompatibilityModule.class.getClassLoader());
            if (method < 0) {
                assertThat(ClassTransformer.class.isAssignableFrom(loaded)
                                || PatchInstaller.class.isAssignableFrom(loaded)).isTrue();
                if (loaded.getDeclaredConstructor().newInstance() instanceof ClassTransformer single) {
                    assertThat(ids.add(single.id())).as(single.id()).isTrue();
                }
            } else {
                // Building the plan runs the method, so a mistake in it shows here
                var patch = loaded.getMethod(parts[0].substring(method + 1), ClassEditor.class);
                assertThat(ids.add(parts[4])).as(parts[4]).isTrue();
                assertThatNoException().isThrownBy(() -> TransformPlan.build(editor -> invoke(patch, editor)));
            }
        }

        List<String> missingAnnotation = new ArrayList<>();
        List<String> missingIndex = new ArrayList<>();
        int found = 0;
        List<Path> classes;
        try (Stream<Path> files = Files.list(root.resolve(self).getParent())) {
            classes = files.filter(file -> {
                String name = file.getFileName().toString();
                return name.endsWith(".class") && !name.contains("$");
            }).toList();
        }
        ClassFile classFile = ClassFile.of();
        for (Path file : classes) {
            ClassModel type = classFile.parse(file);
            String internal = type.thisClass().asInternalName();
            if (internal.equals(shim)
                    || type.flags().has(AccessFlag.ABSTRACT)
                    || type.flags().has(AccessFlag.INTERFACE)) {
                continue;
            }
            boolean isTransformer = type.superclass().map(s -> s.asInternalName().equals(shim)).orElse(false)
                    || type.interfaces().stream().anyMatch(entry -> entry.asInternalName().equals(transformer));
            if (!isTransformer) {
                continue;
            }
            found++;
            RuntimeInvisibleAnnotationsAttribute attr = type.findAttribute(Attributes.runtimeInvisibleAnnotations())
                    .orElse(null);
            boolean annotated = attr != null
                    && attr.annotations().stream().anyMatch(ann -> ann.className().equalsString(annotation));
            if (!annotated) {
                missingAnnotation.add(internal);
            }
            if (!indexed.contains(internal)) {
                missingIndex.add(internal);
            }
        }

        assertThat(found).isGreaterThan(30);
        assertThat(missingAnnotation).isEmpty();
        assertThat(missingIndex).isEmpty();
    }

    @Test
    void aPatchInstallsWhenItsTargetIsPresent() throws Exception {
        GameLoader loader = loader(jar(dir.resolve("barkifier.jar"), BARKIFIER));
        assertInstalls(loader,
                ModPatches.class.getName() + "#barkifier\tbarkifier\t\t" + BARKIFIER + "\tcleanroom:barkifier",
                "cleanroom:barkifier");
    }

    @Test
    void aDisabledOrUntriggeredPatchIsNeverLoaded() throws Exception {
        GameLoader emptyLoader = loader(jar(dir.resolve("empty.jar"), "game/Empty"));
        PatchModules.install(emptyLoader);
        assertThat(emptyLoader.isClassLoaded(ModPatches.class.getName())).isFalse();
        assertThat(emptyLoader.isClassLoaded(CodeChickenLibModule.class.getName())).isFalse();

        GameLoader loader = loader(jar(dir.resolve("barkifier.jar"), BARKIFIER));
        // Loading it would throw
        String missing = "com.cleanroommc.cleanroom.compatibility.DoesNotExistPatchModule";
        boolean previous = CompatibilityConfig.MODS.barkifier;
        CompatibilityConfig.MODS.barkifier = false;
        try {
            PatchModules.install(loader, List.of(missing + "\tbarkifier\t\t" + BARKIFIER + "\t"));
        } finally {
            CompatibilityConfig.MODS.barkifier = previous;
        }
        PatchModules.install(loader, List.of(missing + "\t\t\tgame/AbsentClass\t"));
        PatchModules.install(loader, List.of(missing + "\t\tabsentmod\t\t"));
    }

    private GameLoader loader(Path jar) throws Exception {
        SourceIndex index = Bedrock.scan(BedrockTest.launch(dir), List.of(jar), ScalaProvider::provide);
        return new GameLoader(index, dir, Set.of(), getClass().getClassLoader(),
                name -> !name.startsWith("game/") && !name.equals(BARKIFIER));
    }

}
