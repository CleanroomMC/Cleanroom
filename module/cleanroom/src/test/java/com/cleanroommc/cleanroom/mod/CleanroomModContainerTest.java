/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.mod;

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Code;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Entrypoints;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptors;
import com.cleanroommc.cleanroom.discovery.ModSource;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.ModMetadata;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.event.FMLInterModComms.IMCEvent;
import net.minecraftforge.fml.common.versioning.ArtifactVersion;
import net.minecraftforge.fml.common.versioning.DefaultArtifactVersion;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.registries.IForgeRegistryEntry;
import net.minecraftforge.registries.RegistryBuilder;

import java.io.File;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.params.provider.Arguments.argumentSet;

class CleanroomModContainerTest {

    private static CleanroomModContainer container(String members) {
        List<String> problems = new ArrayList<>();
        ModDescriptor mod = ModDescriptors.parse(("{\"id\": \"example\", \"version\": \"1.2.0\", \"name\": \"Example\""
                        + members + "}").getBytes(UTF_8),
                ModDescriptor.MOD_FILE, "test", problems);
        assertThat(problems).isEmpty();
        File jar = new File("example.jar");
        return new CleanroomModContainer(mod, new ModSource(jar, jar));
    }

    private static Stream<Arguments> peers() {
        String since = ", \"network\": \"required\", \"compatibleSince\": { \"network\": \"1.1.0\" }";
        String server = ", \"network\": { \"client\": \"optional\", \"server\": \"required\" }";
        String recommended = ", \"network\": \"recommended\"";
        Map<String, String> without = Map.of("forge", "14");
        return Stream.of(argumentSet("the same version", "", Map.of("example", "1.2.0"), Side.CLIENT, null),
                argumentSet("another version on a client", "", Map.of("example", "1.1.0"), Side.CLIENT,
                        "the same version"),
                argumentSet("another version on a server", "", Map.of("example", "1.1.0"), Side.SERVER, null),
                argumentSet("a client without the mod", "", Map.of(), Side.CLIENT, "missing on the client"),
                argumentSet("a server without the mod", "", Map.of(), Side.SERVER, null), argumentSet(
                        "a server without a required mod", since, without, Side.SERVER, "missing on the server"),
                argumentSet("a server past the compatible version", since, Map.of("example", "1.1.5"), Side.SERVER,
                        null),
                argumentSet("a server before the compatible version", since, Map.of("example", "1.0.9"), Side.SERVER,
                        "1.1.0 or newer"),
                argumentSet("a client without a mod the server requires", server, without, Side.CLIENT, null),
                argumentSet("a server without a mod the server requires", server, without, Side.SERVER,
                        "missing on the server"),
                argumentSet("a client without a recommended mod", recommended, without, Side.CLIENT, null), argumentSet(
                        "an old recommended mod", recommended, Map.of("example", "0.1"), Side.SERVER, null),
                argumentSet("a client without an optional mod", ", \"network\": \"optional\"", Map.of(), Side.CLIENT,
                        null),
                argumentSet("a client without a server mod", ", \"side\": \"server\"", without, Side.CLIENT, null));
    }

    @Test
    void setupRegistersListenersAndClosesWhenItReturns() {
        CleanroomModContainer container = container("");
        List<String> seen = new ArrayList<>();
        ForgeLifecycle lifecycle = new ForgeLifecycle(null, _ -> { });
        ModSetupImpl<ModSetup> setup = new ModSetupImpl<>(container);
        Milestone<FMLInitializationEvent> init = Milestone.legacy(FMLInitializationEvent.class);

        setup.lifecycle(init, _ -> seen.add("first"))
                .lifecycle(init, _ -> seen.add("second"))
                .lifecycle(Milestone.OBJECTS, () -> seen.add("objects"));
        Milestone.Trigger<String> ready = setup.milestone("ready", String.class);
        setup.lifecycle(ready.milestone(), seen::add);
        assertThatIllegalArgumentException().isThrownBy(() -> setup.milestone("ready", Void.class));
        setup.close();
        lifecycle.sorted(List.of(container));
        lifecycle.run(Milestone.OBJECTS, null);
        lifecycle.run(Milestone.mod(new Identifier("example", "ready"), String.class), "ready");

        assertThat(seen).containsExactly("objects", "first", "second", "ready");
        assertThat(setup.container.descriptor().id()).isEqualTo("example");
        assertThatIllegalStateException()
                .isThrownBy(() -> setup.lifecycle(init, _ -> { }))
                .withMessageContaining("'example'");
    }

    @Test
    void registryHandlesResolveAfterRegistrationAndAcceptMatchingNames() {
        CleanroomModContainer container = container("");
        ResourceLocation registryName = new ResourceLocation("example", "test_entries");
        var registry = new RegistryBuilder<TestEntry>().setName(registryName).setType(TestEntry.class).create();
        var event = new RegistryEvent.Register<>(registryName, registry);
        var calls = new AtomicInteger();
        try (ModSetupImpl<ModSetup> setup = new ModSetupImpl<>(container)) {
            var early = setup.register(TestEntry.class, "first", () -> {
                calls.incrementAndGet();
                return new TestEntry().setRegistryName("example:first");
            });
            var later = setup.register(TestEntry.class, "second", () -> new TestEntry(early.get()));
            assertThatIllegalStateException().isThrownBy(early::get).withMessageContaining("example:first");
            assertThat(calls).hasValue(0);

            container.registerObjects(event);
            container.registerObjects(event);
            assertThat(registry.getValue(new ResourceLocation("example:first"))).isSameAs(early.get());
            assertThat(later.get().first).isSameAs(early.get());
            assertThat(calls).hasValue(1);

            var wrong = setup.register(TestEntry.class, "third",
                    () -> new TestEntry().setRegistryName("example:wrong"));
            assertThatIllegalArgumentException()
                    .isThrownBy(() -> container.registerObjects(event))
                    .withMessageContaining("example:third")
                    .withMessageContaining("example:wrong");
            assertThatIllegalStateException().isThrownBy(wrong::get).withMessageContaining("example:third");
        } finally {
            MinecraftForge.EVENT_BUS.unregister(container);
        }
    }

    @Test
    void identifiersParse() {
        Identifier id = Identifier.parse("A:Path/Name");
        assertThat(id.toString()).isEqualTo("a:path/name");
        assertThat(Identifier.parse(":foo")).isEqualTo(Identifier.parse("foo"));

        ResourceLocation location = new ResourceLocation("a", "path/name");
        assertThat(id).isEqualTo(location).hasSameHashCodeAs(location);
        assertThat(location).isEqualTo(id);
        assertThat(Identifier.parse("test:odd name (2)")).isEqualTo(Identifier.parse("test:odd name (2)"));
    }

    @Test
    void messagesReachCleanroomAndForgeMods() {
        ImagineBreaker breaker = Index.get();
        var named = breaker.declaredField(ModLoading.class, "named");
        Map<String, ModContainer> before = ModLoading.named();
        ModDescriptor plain = container("").descriptor();
        Entrypoints entrypoints = new Entrypoints("example/Sending", null, null, null);
        // A boot scans the test classes too, and must not find an entrypoint in them
        ClassLoader loader = new ClassLoader(getClass().getClassLoader()) {

            @Override
            protected Class<?> findClass(String name) {
                ClassDesc sending = ClassDesc.of(Sending.class.getName());
                byte[] bytes = ClassFile.of()
                        .build(ClassDesc.of(name),
                                builder -> builder
                                        .withFlags(ClassFile.ACC_PUBLIC)
                                        .withSuperclass(sending)
                                        .withInterfaceSymbols(ClassDesc.of(Mod.class.getName()))
                                        .withMethodBody(ConstantDescs.INIT_NAME, ConstantDescs.MTD_void,
                                                ClassFile.ACC_PUBLIC, code -> code
                                                        .aload(0)
                                                        .invokespecial(sending, ConstantDescs.INIT_NAME,
                                                                ConstantDescs.MTD_void)
                                                        .return_()));
                return defineClass(name, bytes, 0, bytes.length);
            }

        };
        File jar = new File("example.jar");
        CleanroomModContainer sender = new CleanroomModContainer(new ModDescriptor(false, plain.id(), plain.version(),
                        plain.name(), plain.kind(), plain.side(), plain.java(), plain.about(), plain.relations(),
                        plain.compatibility(), new Code(List.of(), List.of(), entrypoints, null), plain.instance(),
                        plain.checkForTamper(), plain.tamper(), plain.custom()),
                new ModSource(jar, jar));
        CleanroomModContainer receiver = ForgeLifecycleTest.container("receiver");
        ModMetadata metadata = new ModMetadata();
        metadata.modId = "legacy";
        ModContainer legacy = new DummyModContainer(metadata);
        breaker.set(null, named, Map.of("example", sender, "receiver", receiver, "legacy", legacy));
        try {
            List<String> seen = new ArrayList<>();
            ForgeLifecycle lifecycle = new ForgeLifecycle(null, _ -> { });
            receiver.communicate(message -> seen.add(message.toString()));
            receiver.registerBus(null, null);
            Sending.setup = setup -> setup.communicate("receiver", "list", () -> List.of(seen.size()))
                    .communicate("legacy", "text", () -> "hello")
                    .communicate("legacy", "function", () -> (Function<String, Integer>) String::length)
                    .communicate("absent", "text", () -> {
                        throw new AssertionError("an absent mod's value is never made");
                    })
                    .lifecycle(Milestone.OBJECTS, () -> seen.add("registered"));
            sender.setup(loader, false);
            lifecycle.sorted(List.of(sender, receiver));
            lifecycle.run(Milestone.OBJECTS, null);
            lifecycle.run(LaunchPasses.MESSAGES, null);

            assertThat(seen).containsExactly("registered", "ModMessage[sender=example, key=list, value=[1]]");
            IMCEvent received = new IMCEvent();
            received.applyModContainer(legacy);
            assertThat(received.getMessages()).hasSize(2);
            assertThat(received.getMessages().getFirst()).satisfies(message -> {
                assertThat(message.getSender()).isEqualTo("example");
                assertThat(message.getStringValue()).isEqualTo("hello");
                assertThat(message.getFunctionValue(String.class, Integer.class)).isEmpty();
            });
            assertThat(received.getMessages().getLast()).satisfies(message -> {
                assertThat(message.isFunctionMessage()).isTrue();
                assertThat(message.getFunctionValue(String.class, Integer.class)
                                .orElseThrow()
                                .apply("hello")).isEqualTo(5);
            });

            Sending.setup = setup -> setup.communicate("legacy", "wrong", () -> 5);
            lifecycle = new ForgeLifecycle(null, _ -> { });
            sender = new CleanroomModContainer(sender.descriptor(), new ModSource(jar, jar));
            sender.setup(loader, false);
            lifecycle.sorted(List.of(sender));
            ForgeLifecycle failing = lifecycle;
            assertThatThrownBy(() -> failing.run(Milestone.OBJECTS,
                    null)).hasStackTraceContaining("Mod 'example' sent 'wrong' to the Forge mod 'legacy' as "
                            + "java.lang.Integer");
        } finally {
            breaker.set(null, named, before);
        }
    }

    @Test
    void dependenciesBecomeForgesRequirementsAndOrder() {
        CleanroomModContainer container = container("""
                                                    , "requires": { "jei": "[4.16,)", "late": { "order": "before" } }, "optional": { "crafttweaker": "*" },
                                                    "conflicts": { "optifine": { "version": "[1,2)", "reason": "Breaks rendering." } },
                                                    "before": ["somemod"], "after": ["othermod"]
                                                    """);

        assertThat(container.getRequirements())
                .extracting(ArtifactVersion::getLabel)
                .containsExactlyInAnyOrder("jei", "late");
        assertThat(container.getDependencies())
                .extracting(ArtifactVersion::getLabel)
                .containsExactly("jei", "crafttweaker", "othermod");
        assertThat(container.getDependants()).extracting(ArtifactVersion::getLabel).containsExactly("late", "somemod");
        assertThat(container.getSortingRules()).isEqualTo("required-after:jei@[4.16,);required-before:late;after:crafttweaker;before:somemod;after:othermod");
        assertThat(container.getRequirements()
                        .stream()
                        .filter(requirement -> requirement.getLabel().equals("jei"))
                        .findFirst()
                        .orElseThrow()
                        .containsVersion(new DefaultArtifactVersion("jei", "4.15"))).isFalse();
        assertThat(container.conflicts(Obj2ObjMap.of("optifine", new DefaultArtifactVersion("optifine", "1.5")),
                Obj2ObjMap.of()))
                .singleElement()
                .asString()
                .contains("conflicts with optifine 1.5", "Breaks rendering.");
        assertThat(container.conflicts(Obj2ObjMap.of("optifine", new DefaultArtifactVersion("optifine", "2.0")),
                Obj2ObjMap.of())).isEmpty();
    }

    @ParameterizedTest
    @MethodSource("peers")
    void peersAreCheckedAgainstPresenceAndCompatibleSince(String members, Map<String, String> mods, Side side,
            @Nullable String problem) {
        String found = container(members).compatible(mods, side);
        if (problem == null) {
            assertThat(found).isNull();
        } else {
            assertThat(found).contains(problem);
        }
    }

    public static class Sending {

        static Consumer<ModSetup> setup;

        public void setup(ModSetup mod) {
            setup.accept(mod);
        }

    }

    private static final class TestEntry extends IForgeRegistryEntry.Impl<TestEntry> {

        private final TestEntry first;

        TestEntry() {
            this(null);
        }

        TestEntry(TestEntry first) {
            this.first = first;
        }

    }

}
