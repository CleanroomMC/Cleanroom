/*
 * Minecraft Forge
 * Copyright (c) 2016-2020.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation version 2.1
 * of the License.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301  USA
 */

package net.minecraftforge.fml.test;

import net.minecraftforge.fml.common.versioning.DependencyParser;
import net.minecraftforge.fml.relauncher.Side;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

public class DependencyParserTest
{
    private static final String MOD = "supermod3000@[1.2,)";

    private static void assertParsed(Side side, String dependencies, List<String> requirements, List<String> dependants, List<String> after)
    {
        DependencyParser.DependencyInfo info = new DependencyParser("test", side).parseDependencies(dependencies);
        assertThat(info.requirements).extracting(Object::toString).containsExactlyInAnyOrderElementsOf(requirements);
        assertThat(info.dependants).extracting(Object::toString).containsExactlyInAnyOrderElementsOf(dependants);
        assertThat(info.dependencies).extracting(Object::toString).containsExactlyInAnyOrderElementsOf(after);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = { "", ";;;;;;;", ";  ;   ;    ;     ;      ;       ;        " })
    public void testParsingNothing(String dependencies)
    {
        assertParsed(Side.CLIENT, dependencies, List.of(), List.of(), List.of());
    }

    @Test
    public void testParsingInstructions()
    {
        for (Side side : Side.values())
        {
            assertParsed(side, "required:" + MOD, List.of(MOD), List.of(), List.of());
            assertParsed(side, "before:" + MOD, List.of(), List.of(MOD), List.of());
            assertParsed(side, "after:" + MOD, List.of(), List.of(), List.of(MOD));
            assertParsed(side, "after:supermod2000@[1.3,);required-before:yetanothermod;required:modw",
                    List.of("yetanothermod", "modw"), List.of("yetanothermod"), List.of("supermod2000@[1.3,)"));
        }
    }

    @Test
    public void testParsingOrderAroundAll()
    {
        assertParsed(Side.CLIENT, "before:*", List.of(), List.of("*"), List.of());
        assertParsed(Side.CLIENT, "after:*", List.of(), List.of(), List.of("*"));
    }

    @Test
    public void testParsingSided()
    {
        String client = "client-after:" + MOD + ";client-required:testmod2;client-before:testmod3";
        String server = "server-after:" + MOD + ";server-required:testmod2;server-before:testmod3";
        assertParsed(Side.CLIENT, client, List.of("testmod2"), List.of("testmod3"), List.of(MOD));
        assertParsed(Side.SERVER, client, List.of(), List.of(), List.of());
        assertParsed(Side.SERVER, server, List.of("testmod2"), List.of("testmod3"), List.of(MOD));
        assertParsed(Side.CLIENT, server, List.of(), List.of(), List.of());
    }
}
