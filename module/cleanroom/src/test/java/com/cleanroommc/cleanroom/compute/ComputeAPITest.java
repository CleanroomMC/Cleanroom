package com.cleanroommc.cleanroom.compute;

import com.cleanroommc.cleanroom.compute.cmd.CommandQueue;
import com.cleanroommc.cleanroom.compute.errors.HeaderParsingException;
import com.cleanroommc.cleanroom.compute.programs.ComputeProgram;

import it.unimi.dsi.fastutil.objects.ObjectArraySet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;

import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ForgeTestRunner.Isolated
@ExtendWith(OpenCLTest.class)
public class ComputeAPITest {

    @Test
    public void headerGetTest() {
        final String good = """
                            #include     <forge/long.h>
                            #include /* comment */ <forge/comment.h>
                            #include/*comment2*/<forge/comment2.h>
                            #include<forge/packed.h>
                            #include <forge/normal.h>
                            //#include <forge/no.h>
                            /*
                             * #include <forge/neither.h>
                             */
                            """;
        final String bad = "#include gdgrgneisb <forge/gibberish.h>";
        Set<ResourceLocation> goodHeaders = Set.of(new ResourceLocation("forge", "long.h"), new ResourceLocation(
                        "forge", "comment.h"),
                new ResourceLocation("forge", "comment2.h"), new ResourceLocation("forge", "packed.h"),
                new ResourceLocation("forge", "normal.h"));
        Set<ResourceLocation> headers = new ObjectArraySet<>();
        assertThatCode(() -> headers.addAll(ComputeProgram.getHeadersFromFile(good, new ResourceLocation("forge",
                        "program")))).doesNotThrowAnyException();
        for (ResourceLocation rl : goodHeaders) {
            assertThat(headers.contains(rl)).isTrue();
        }
        assertThat(headers.contains(new ResourceLocation("forge", "no.h"))).isFalse();
        assertThat(headers.contains(new ResourceLocation("forge", "neither.h"))).isFalse();
        assertThatThrownBy(() -> ComputeProgram.getHeadersFromFile(bad, new ResourceLocation("forge",
                        "program"))).isInstanceOf(HeaderParsingException.class);
    }

    @Test
    public void compileTest() {
        assertThatCode(() -> Compute.instance()
                .registerProgram(new ResourceLocation("cleanroom", "program"))).doesNotThrowAnyException();
        assertThatCode(() -> Compute.instance().compilePrograms()).doesNotThrowAnyException();
    }

    @Test
    public void commandQueueTest() {
        assertThatCode(() -> Compute.instance()
                .registerProgram(new ResourceLocation("cleanroom", "program"))).doesNotThrowAnyException();
        assertThatCode(() -> Compute.instance().compilePrograms()).doesNotThrowAnyException();
        AtomicReference<CommandQueue> tmp = new AtomicReference<>();
        assertThatCode(() -> tmp.set(Compute.instance().queueDispatch.dispatch("queue"))).doesNotThrowAnyException();
        CommandQueue queue = tmp.get();
        assertThat(queue).isNotNull();
        assertThatCode(queue::close).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = { "/", "/* *", "#include /* *", "// trailing /" })
    void trailingLookaheadDoesNotReadPastSource(String source) {
        assertThatCode(() -> ComputeProgram.getHeadersFromFile(source, new ResourceLocation("test",
                        "program"))).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @ValueSource(strings = {
                    "#if X\n#include <test/header.h>", "#endif\n#include <test/header.h>",
                    "#\n#include <test/header.h>", "# include <test/header.h>"
            })
    void findsIncludeAfterShortDirective(String source) {
        assertThat(ComputeProgram.getHeadersFromFile(source, new ResourceLocation("test", "program"))).isEqualTo(Set.of(
                new ResourceLocation("test", "header.h")));
    }

}
