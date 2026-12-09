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

import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptors;
import com.cleanroommc.cleanroom.boot.bedrock.Source;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScans;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScans.Target;
import com.cleanroommc.cleanroom.mod.ModSetup;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import com.cleanroommc.cleanroom.util.Sided;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.cleanroommc.test.TestZips.bytes;
import static org.assertj.core.api.Assertions.assertThat;

class SidedStepTest {

    private boolean prevClient;
    private boolean prevDeobf;
    private boolean prevDev;

    private static List<String> syntheticMethods(byte[] bytes) {
        ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        List<String> names = new ArrayList<>();
        for (MethodNode method : node.methods) {
            if ((method.access & Opcodes.ACC_SYNTHETIC) != 0) {
                names.add(method.name);
            }
        }
        return names;
    }

    private static Class<?> defineTransformed(Class<?> fixture, boolean client, boolean dev, String blockedClass)
            throws IOException {
        byte[] raw = bytes(fixture);
        byte[] transformed = new SidedStep(client, dev).transform(fixture.getName().replace('.', '/'), raw);
        IsolatingLoader loader = new IsolatingLoader(SidedStepTest.class.getClassLoader(), fixture.getName(),
                transformed, blockedClass);
        try {
            return loader.loadClass(fixture.getName());
        } catch (ClassNotFoundException e) {
            throw new AssertionError("Failed to load transformed " + fixture.getName(), e);
        }
    }

    @BeforeEach
    void captureEnvironment() {
        prevClient = CleanroomEnvironment.side().isClient();
        prevDeobf = CleanroomEnvironment.isDeobfuscated();
        prevDev = CleanroomEnvironment.isDevelopment();
    }

    @AfterEach
    void restoreEnvironment() {
        CleanroomEnvironment.setup(prevClient, prevDeobf, prevDev);
    }

    @Test
    void handlesOnlyCleanroomMods() {
        List<String> problems = new ArrayList<>();
        ModDescriptor mod = ModDescriptors.parse(
                "{\"id\": \"example\", \"version\": \"1.0.0\"}".getBytes(StandardCharsets.UTF_8),
                ModDescriptor.MOD_FILE, "test", problems);
        ModDescriptor stratum = ModDescriptors.parse(
                "{\"id\": \"pack\", \"version\": \"1.0.0\"}".getBytes(StandardCharsets.UTF_8),
                ModDescriptor.STRATUM_FILE, "test", problems);
        assertThat(problems).isEmpty();

        Source modSource = new Source(Path.of("mod.jar"), Source.Origin.MOD);
        Source gameSource = new Source(Path.of("game.jar"), Source.Origin.GAME);
        SourceScan cleanroomJson = SourceScans.of(modSource, Map.of(), Map.of(Facets.MOD, mod));
        SourceScan cleanroomLegacy = SourceScans.of(modSource, Map.of(), Map.of(Facets.PRE_BEDROCK_MOD, true));
        SourceScan forgeMod = SourceScans.of(modSource, Map.of());
        SourceScan stratumScan = SourceScans.of(modSource, Map.of(), Map.of(Facets.MOD, stratum));
        SourceScan gameScan = SourceScans.of(gameSource, Map.of());

        SidedStep step = new SidedStep(true, false);
        assertThat(step.handles(new Target("example/Mod", cleanroomJson))).isTrue();
        assertThat(step.handles(new Target("example/Mod", cleanroomLegacy))).isTrue();
        assertThat(step.handles(new Target("example/Mod", forgeMod))).isFalse();
        assertThat(step.handles(new Target("example/Mod", stratumScan))).isFalse();
        assertThat(step.handles(new Target("example/Mod", gameScan))).isFalse();
        assertThat(step.handles(new Target("example/Mod", null))).isFalse();
    }

    @Test
    void stripsClientInlineLambdaNestedLambdaMethodRefAndCapturesOnServer() throws Exception {
        byte[] raw = bytes(ClientFixture.class);
        assertThat(syntheticMethods(raw)).isNotEmpty();

        byte[] transformed = new SidedStep(false, false).transform(ClientFixture.class.getName().replace('.', '/'),
                raw);
        assertThat(syntheticMethods(transformed)).isEmpty();

        CleanroomEnvironment.setup(false, prevDeobf, false);
        Class<?> type = defineTransformed(ClientFixture.class, false, false, MissingClient.class.getName());
        Object instance = type.getDeclaredConstructor().newInstance();
        @SuppressWarnings("unchecked") List<String> out = (List<String>) type.getMethod("run", String.class, int.class,
                long.class, double.class)
                .invoke(instance, "obj", 7, 42L, 3.5);
        assertThat(out).isEmpty();
    }

    @Test
    void stripsModSetupChainedAndMultilineLambdas() throws Exception {
        byte[] raw = bytes(ModSetupFixture.class);
        byte[] onServer = new SidedStep(false, false).transform(ModSetupFixture.class.getName().replace('.', '/'), raw);
        assertThat(syntheticMethods(onServer)).hasSize(1);

        byte[] onClient = new SidedStep(true, false).transform(ModSetupFixture.class.getName().replace('.', '/'), raw);
        assertThat(syntheticMethods(onClient)).hasSize(1);

        List<String> log = new ArrayList<>();
        ModSetup stub = (ModSetup) Proxy.newProxyInstance(ModSetup.class.getClassLoader(),
                new Class<?>[] { ModSetup.class }, (proxy, method, args) -> {
                    if ("onClient".equals(method.getName())) {
                        Sided.onClient((Runnable) args[0]);
                        return proxy;
                    }
                    if ("onServer".equals(method.getName())) {
                        Sided.onServer((Runnable) args[0]);
                        return proxy;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });

        CleanroomEnvironment.setup(false, prevDeobf, false);
        Class<?> serverType = defineTransformed(ModSetupFixture.class, false, false, MissingClient.class.getName());
        serverType.getMethod("setup", ModSetup.class, List.class).invoke(null, stub, log);
        assertThat(log).containsExactly("mod-server");

        log.clear();
        CleanroomEnvironment.setup(true, prevDeobf, false);
        Class<?> clientType = defineTransformed(ModSetupFixture.class, true, false, MissingServer.class.getName());
        clientType.getMethod("setup", ModSetup.class, List.class).invoke(null, stub, log);
        assertThat(log).containsExactly("mod-client");
    }

    private static final class IsolatingLoader extends ClassLoader {

        private final String fixtureName;
        private final byte[] fixtureBytes;
        private final String blockedClass;

        IsolatingLoader(ClassLoader parent, String fixtureName, byte[] fixtureBytes, String blockedClass) {
            super(parent);
            this.fixtureName = fixtureName;
            this.fixtureBytes = fixtureBytes;
            this.blockedClass = blockedClass;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.equals(blockedClass)) {
                throw new ClassNotFoundException("Blocked opposite-side class: " + name);
            }
            if (name.equals(fixtureName)) {
                Class<?> existing = findLoadedClass(name);
                if (existing != null) {
                    return existing;
                }
                Class<?> defined = defineClass(name, fixtureBytes, 0, fixtureBytes.length);
                if (resolve) {
                    resolveClass(defined);
                }
                return defined;
            }
            return super.loadClass(name, resolve);
        }

    }

    public static final class MissingClient {

        public static List<String> log;

        private MissingClient() { }

        public static void record(String value) {
            log.add(value);
        }

        public static void recordRef() {
            log.add("ref:client");
        }

    }

    public static final class MissingServer {

        public static List<String> log;

        private MissingServer() { }

        public static void record(String value) {
            log.add(value);
        }

        public static void recordRef() {
            log.add("ref:server");
        }

    }

    public static final class ClientFixture {

        private final String tag = "self";

        public List<String> run(String obj, int i, long l, double d) {
            List<String> out = new ArrayList<>();
            Sided.onClient(() -> {
                MissingClient.log = out;
                MissingClient.record("client:" + this.tag + ":" + obj + ":" + i + ":" + l + ":" + d);
                Runnable nested = () -> MissingClient.record("nested:" + i);
                nested.run();
            });
            Sided.onClient(MissingClient::recordRef);
            return out;
        }

    }

    public static final class ModSetupFixture {

        private ModSetupFixture() { }

        public static void setup(ModSetup mod, List<String> out) {
            mod.onClient(() -> {
                MissingClient.log = out;
                MissingClient.record("mod-client");
            }).onServer(() -> {
                MissingServer.log = out;
                MissingServer.record("mod-server");
            });
        }

    }

}
