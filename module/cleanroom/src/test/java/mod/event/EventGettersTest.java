/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package mod.event;

import com.cleanroommc.cleanroom.bedrock.legacy.ModApiStep;
import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.bedrock.Bedrock;
import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;
import com.cleanroommc.cleanroom.boot.transform.ByteTransformer;
import com.cleanroommc.cleanroom.event.legacy.EventGetters;
import com.cleanroommc.test.TestZips;
import com.cleanroommc.test.strata.BedrockTest;
import zone.rong.imaginebreaker.Index;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraftforge.fml.common.ModAPIManager;
import net.minecraftforge.fml.common.Optional;
import net.minecraftforge.fml.common.asm.transformers.ModAPITransformer;
import net.minecraftforge.fml.common.discovery.ASMDataTable;
import net.minecraftforge.fml.common.discovery.ModCandidate;
import net.minecraftforge.fml.common.eventhandler.Cancelable;
import net.minecraftforge.fml.common.eventhandler.Event;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

public class EventGettersTest {

    @Test
    void annotationsOverrideOnlyInheritedGetters(@TempDir Path dir) throws Exception {
        Map<String, byte[]> classes = new HashMap<>();
        for (Class<?> type : List.of(Parent.class, Annotated.class, Own.class, Plain.class, Excluded.class)) {
            classes.put(TestZips.entry(type), TestZips.bytes(type));
        }
        Path jar = Files.write(dir.resolve("events.jar"), TestZips.zip(classes));
        var index = Bedrock.scan(BedrockTest.launch(dir), List.of(jar), ScalaProvider::provide);
        GameLoader loader = new GameLoader(index, dir, Set.of(), getClass().getClassLoader(),
                name -> !classes.containsKey(name + ".class"));
        loader.register(EventGetters.TRANSFORMER);
        loader.addTransformerExclusion(Excluded.class.getName());
        Event event = (Event) Index.get().allocate(loader.loadClass(Annotated.class.getName()));
        assertThat(event.isCancelable()).isTrue();
        assertThat(event.hasResult()).isTrue();
        for (Class<?> type : List.of(Own.class, Plain.class, Excluded.class)) {
            String name = type.getName();
            byte[] bytes = classes.get(name.replace('.', '/') + ".class");
            assertThat(loader.runTransformers(name, name, bytes)).isSameAs(bytes);
        }

        ASMDataTable table = new ASMDataTable();
        table.addASMData(new ModCandidate(null, null, null), Optional.Method.class.getName(), Own.class.getName(),
                "isCancelable()Z", Map.of("modid", "missingmod"));
        ModAPITransformer api = new ModAPITransformer();
        api.initTable(table);
        loader.register(new ModApiStep(api, table), ByteTransformer.Band.LAST, 0);

        var containers = Index.get().declaredField(ModAPIManager.class, "apiContainers");
        Object previous = Index.get().get(ModAPIManager.INSTANCE, containers);
        try {
            Index.get().set(ModAPIManager.INSTANCE, containers, Map.of());
            Event stripped = (Event) Index.get().allocate(loader.loadClass(Own.class.getName()));
            assertThat(stripped.isCancelable()).isFalse();
        } finally {
            Index.get().set(ModAPIManager.INSTANCE, containers, previous);
        }
    }

    public static class Parent extends Event {

        @Override
        public boolean isCancelable() {
            return false;
        }

        @Override
        public boolean hasResult() {
            return false;
        }

    }

    @Cancelable
    @Event.HasResult
    public static class Annotated extends Parent { }

    @Cancelable
    public static class Own extends Parent {

        @Optional.Method(modid = "missingmod")
        @Override
        public boolean isCancelable() {
            return true;
        }

    }

    @Cancelable
    public static class Excluded extends Parent { }

    @Cancelable
    public static class Plain extends Event { }

}
