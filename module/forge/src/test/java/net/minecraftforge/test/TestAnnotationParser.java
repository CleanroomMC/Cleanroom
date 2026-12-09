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

package net.minecraftforge.test;

import com.cleanroommc.test.TestZips;
import net.minecraftforge.fml.common.discovery.ASMDataTable;
import net.minecraftforge.fml.common.discovery.ASMDataTable.ASMData;
import net.minecraftforge.fml.common.discovery.ContainerType;
import net.minecraftforge.fml.common.discovery.ModCandidate;
import net.minecraftforge.fml.common.discovery.asm.ASMModParser;
import net.minecraftforge.fml.common.discovery.json.JsonAnnotationLoader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.Type;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

public class TestAnnotationParser
{
    private @interface Marker
    {
        int value();
    }

    @Marker(1)
    private static class Fixture
    {
        @Marker(2)
        int field;

        @Marker(3)
        void handle(String event) {}
    }

    @Test
    void classAndAnnotationCacheDescribeTheSameMembers(@TempDir Path dir) throws IOException
    {
        String owner = Type.getInternalName(Fixture.class);
        String entry = owner + ".class";
        String json = """
                {"%1$s": {"name": "%1$s", "annotations": [
                  {"type":"CLASS", "name":"%2$s", "target":"%1$s", "value":{"type":"INT","value":"1"}},
                  {"type":"FIELD", "name":"%2$s", "target":"field", "value":{"type":"INT","value":"2"}},
                  {"type":"METHOD", "name":"%2$s", "target":"handle(Ljava/lang/String;)V", "value":{"type":"INT","value":"3"}}
                ]}}
                """.formatted(owner, Type.getDescriptor(Marker.class));
        Path jar = dir.resolve("fixture.jar");
        Files.write(jar, TestZips.zip(Map.of(entry, TestZips.bytes(Fixture.class),
                JsonAnnotationLoader.ANNOTATION_JSON, json.getBytes(StandardCharsets.UTF_8))));

        ModCandidate candidate = new ModCandidate(jar.toFile(), jar.toFile(), ContainerType.JAR);
        ASMDataTable asm = new ASMDataTable();
        ASMDataTable cached = new ASMDataTable();
        try (ZipFile zip = new ZipFile(jar.toFile());
             InputStream code = zip.getInputStream(zip.getEntry(entry));
             InputStream annotations = zip.getInputStream(zip.getEntry(JsonAnnotationLoader.ANNOTATION_JSON)))
        {
            new ASMModParser(code).sendToTable(asm, candidate);
            JsonAnnotationLoader.loadJson(annotations, candidate, cached);
        }

        String name = Fixture.class.getName();
        for (ASMDataTable table : List.of(asm, cached))
        {
            assertThat(table.getAll(Marker.class))
                    .extracting(ASMData::getClassName, ASMData::getObjectName, ASMData::getAnnotationInfo)
                    .containsExactlyInAnyOrder(
                            tuple(name, name, Map.of("value", 1)),
                            tuple(name, "field", Map.of("value", 2)),
                            tuple(name, "handle(Ljava/lang/String;)V", Map.of("value", 3)));
        }
    }
}
