package com.cleanroommc.compute;

import com.cleanroommc.compute.cmd.CommandQueue;
import com.cleanroommc.compute.errors.HeaderParsingException;
import com.cleanroommc.compute.programs.ComputeProgram;

import it.unimi.dsi.fastutil.objects.ObjectArraySet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeTestRunner;

import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        assertDoesNotThrow(() -> headers.addAll(ComputeProgram.getHeadersFromFile(good, new ResourceLocation("forge",
                        "program"))));
        for (ResourceLocation rl : goodHeaders) {
            assertTrue(headers.contains(rl));
        }
        assertFalse(headers.contains(new ResourceLocation("forge", "no.h")));
        assertFalse(headers.contains(new ResourceLocation("forge", "neither.h")));
        assertThrows(HeaderParsingException.class, () -> ComputeProgram.getHeadersFromFile(bad, new ResourceLocation(
                                "forge", "program")));
    }

    @Test
    public void compileTest() {
        assertDoesNotThrow(() -> Compute.instance().registerProgram(new ResourceLocation("cleanroom", "program")));
        assertDoesNotThrow(() -> Compute.instance().compilePrograms());
    }

    @Test
    public void commandQueueTest() {
        assertDoesNotThrow(() -> Compute.instance().registerProgram(new ResourceLocation("cleanroom", "program")));
        assertDoesNotThrow(() -> Compute.instance().compilePrograms());
        AtomicReference<CommandQueue> tmp = new AtomicReference<>();
        assertDoesNotThrow(() -> tmp.set(Compute.instance().queueDispatch.dispatch("queue")));
        CommandQueue queue = tmp.get();
        assertNotNull(queue);
        assertDoesNotThrow(queue::close);
    }

    @ParameterizedTest
    @ValueSource(strings = { "/", "/* *", "#include /* *", "// trailing /" })
    void trailingLookaheadDoesNotReadPastSource(String source) {
        assertDoesNotThrow(() -> ComputeProgram.getHeadersFromFile(source, new ResourceLocation("test", "program")));
    }

    @ParameterizedTest
    @ValueSource(strings = {
                    "#if X\n#include <test/header.h>", "#endif\n#include <test/header.h>",
                    "#\n#include <test/header.h>", "# include <test/header.h>"
            })
    void findsIncludeAfterShortDirective(String source) {
        assertEquals(Set.of(new ResourceLocation("test", "header.h")), ComputeProgram.getHeadersFromFile(source,
                        new ResourceLocation("test", "program")));
    }

}
