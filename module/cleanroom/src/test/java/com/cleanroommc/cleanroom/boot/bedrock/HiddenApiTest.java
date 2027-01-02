/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

import com.cleanroommc.cleanroom.boot.scala.provider.ScalaProvider;
import com.cleanroommc.cleanroom.event.Events;
import com.cleanroommc.cleanroom.mod.Mods;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.event.entity.player.UseHoeEvent;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.eventhandler.Event;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.io.File;
import java.io.IOException;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static com.cleanroommc.test.TestZips.bytes;
import static com.cleanroommc.test.TestZips.entry;
import static com.cleanroommc.test.TestZips.zip;
import static com.cleanroommc.test.strata.BedrockTest.launch;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class HiddenApiTest {

    private static final String CACHE = "cleanroom.bedrock.cache";

    @TempDir Path dir;

    /**
     * Cleanroom's own classes, without the tests'.
     */
    private static List<Path> game() {
        return Stream.of(System.getProperty("java.class.path").split(File.pathSeparator))
                .map(Path::of)
                .filter(Files::isDirectory)
                .filter(path -> !path.endsWith("test"))
                .toList();
    }

    private static String line(String element) {
        return element.replace('/', '.') + (element.endsWith("/") ? "*" : "");
    }

    @BeforeEach
    @AfterEach
    void noCache() {
        System.setProperty(CACHE, "false");
    }

    @Test
    void namesEveryHiddenUseWithItsReplacement() throws IOException {
        jar("old", true, Old.class, Inherits.class, Overrides.class);

        String name = HiddenApiTest.class.getName();
        String events = " (use com.cleanroommc.cleanroom.event.Events)";
        assertThat(problems()).contains("net.minecraftforge.common.MinecraftForge.EVENT_BUS" + events + " in " + name
                        + "$Old",
                "net.minecraftforge.fml.common.eventhandler.SubscribeEvent" + events + " in " + name + "$Old",
                "net.minecraftforge.fml.common.Loader (use com.cleanroommc.cleanroom.mod.Mods) in " + name + "$Old",
                "net.minecraftforge.fml.common.eventhandler.Event.setCanceled()" + events + " in " + name + "$Inherits",
                "overriding net.minecraftforge.fml.common.eventhandler.Event.isCanceled()" + events + " in " + name
                        + "$Overrides");
    }

    @Test
    void acceptsVisibleApiTextAndForgeMods() throws IOException {
        jar("fine", true, Fine.class);
        jar("forge", false, Old.class, Inherits.class, LegacyEvent.class);

        assertThat(problems()).isEmpty();
    }

    @Test
    void theAnnotationsMatchTheCommittedDiff() throws IOException {
        HiddenApi api = new HiddenApi(Bedrock.scan(launch(dir), game(), ScalaProvider::provide));
        Set<String> marked = new TreeSet<>();
        api.hidden().forEach((element, replacement) -> {
            if (!element.contains(" ")) {
                marked.add("- " + line(element) + (replacement.isEmpty() ? "" : ", use " + replacement));
            }
        });
        api.exposed().forEach(element -> marked.add("+ " + line(element)));

        Path diff = Path.of(System.getProperty("cleanroom.test.userdevDiff"));
        assertThat(Files.readAllLines(diff).stream().filter(line -> line.startsWith("- ") || line.startsWith("+ ")))
                .isNotEmpty()
                .isSubsetOf(marked);
    }

    private void jar(String id, boolean cleanroom, Class<?>... types) throws IOException {
        Map<String, byte[]> entries = new HashMap<>();
        entries.put(cleanroom ? "mod.json" : "mcmod.info",
                (cleanroom
                        ? "{\"id\": \"" + id + "\", \"version\": \"1\"}"
                        : "[{\"modid\": \"" + id + "\"}]").getBytes(StandardCharsets.UTF_8));
        for (Class<?> type : types) {
            entries.put(entry(type), bytes(type));
        }
        Files.createDirectories(dir.resolve("mods"));
        Files.write(dir.resolve("mods/" + id + ".jar"), zip(entries));
    }

    private List<String> problems() {
        return problems(game());
    }

    private List<String> problems(List<Path> game) {
        ScanReport report = catchThrowableOfType(ScanReport.class, () -> Bedrock.scan(launch(dir), game,
                        ScalaProvider::provide));
        return report == null ? List.of() : report.getMessage().lines().map(String::strip).toList();
    }

    @Retention(RetentionPolicy.CLASS)
    @interface Target {

        String value();

    }

    static final class Old {

        @SubscribeEvent
        public static void hurt(LivingHurtEvent event) { }

        static void register() {
            MinecraftForge.EVENT_BUS.register(Old.class);
            Loader.instance();
        }

    }

    static final class Inherits {

        static void cancel(LivingHurtEvent event) {
            event.setCanceled(true);
        }

    }

    static final class Overrides extends LivingHurtEvent {

        Overrides() {
            super(null, null, 0);
        }

        @Override
        public boolean isCanceled() {
            return false;
        }

    }

    static class LegacyEvent extends Event { }

    static final class Fine {

        @SideOnly(Side.CLIENT)
        @Target("Lnet/minecraftforge/fml/common/eventhandler/EventBus;post(Lnet/minecraftforge/fml/common/eventhandler/Event;)Z")
        static String describe() {
            return "Lnet/minecraftforge/fml/common/eventhandler/Event;" + Mods.isLoaded("jei");
        }

        static void register() {
            Events.on(LivingHurtEvent.class).listen(event -> event.setAmount(0));
            Events.on(UseHoeEvent.class).listen(event -> event.result(event.result()));
        }

    }

}
