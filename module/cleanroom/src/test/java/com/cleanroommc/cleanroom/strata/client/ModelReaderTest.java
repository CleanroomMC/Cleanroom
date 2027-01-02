/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.client;

import com.cleanroommc.cleanroom.strata.dialect.DirectJson;
import zone.rong.imaginebreaker.Index;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonDeserializer;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

import org.spongepowered.asm.mixin.transformer.meta.MixinMerged;

import net.minecraft.client.renderer.block.model.BlockPart;
import net.minecraft.client.renderer.block.model.ModelBlock;
import org.lwjgl.util.vector.Vector3f;

import java.io.StringReader;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * The streaming model reader against vanilla's Gson adapters.
 */
class ModelReaderTest {

    private static final Field SERIALIZER = Index.get().declaredField(ModelBlock.class, "SERIALIZER");
    private static final Gson VANILLA;
    private static final String ELEMENT = "{\"elements\":[{\"from\":%s,\"to\":[16,16,16],%s\"faces\":{%s}}]}";
    private static final String UP = "\"up\":{\"texture\":\"#a\"}";

    static {
        Index.get().ensureInitialized(ModelBlock.class);
        VANILLA = (Gson) Index.get().get(null, SERIALIZER);
    }

    private static ModelBlock vanilla(String json) throws Exception {
        return DirectJson.of(VANILLA).read(new StringReader(json), ModelBlock.class);
    }

    private static ModelBlock stream(String json) throws Exception {
        return ModelReader.stream(new StringReader(json), null);
    }

    private static List<String> refused() {
        return List.of(ELEMENT.formatted("[0,0,0]", "", ""), ELEMENT.formatted("[0,0]", "", UP), ELEMENT.formatted(
                        "[0,33,0]", "", UP),
                ELEMENT.formatted("[\"0\",0,0]", "", UP), ELEMENT.formatted("[0,0,0]", "",
                        "\"top\":{\"texture\":\"#a\"}"),
                ELEMENT.formatted("[0,0,0]", "", "\"up\":{\"texture\":\"#a\",\"rotation\":45}"), ELEMENT.formatted(
                        "[0,0,0]", "", "\"up\":{}"),
                ELEMENT.formatted("[0,0,0]", "\"shade\":1,", UP), ELEMENT.formatted("[0,0,0]",
                        "\"rotation\":{\"origin\":[8,8,8],\"axis\":\"y\",\"angle\":30},", UP),
                "{\"overrides\":[{\"model\":\"a\"}]}", "{\"textures\":{\"a\":\"b\"} // a comment\n}");
    }

    @ParameterizedTest
    @ValueSource(strings = {
                    "{}",
                    "{\"parent\":\"block/cube_all\",\"textures\":{\"all\":\"blocks/stone\",\"n\":7},\"ambientocclusion\":\"false\"}",
                    """
                    {"parent":"item/generated","textures":{"layer0":"items/bow"},
                     "overrides":[{"predicate":{"pulling":1,"pull":0.65},"model":"item/bow_pulling_1"}],
                     "display":{"thirdperson_righthand":{"rotation":[-80,260,-40],"translation":[-1,-2,2.5],"scale":[0.9,0.9,0.9]},
                                "firstperson_lefthand":{"rotation":[0,90,-25],"translation":[100,3.2,-200],"scale":[9,-9,0.68]},
                                "gui":{"scale":[0.5,0.5,0.5]},"unknown":{"x":1}}}""",
                    """
                    {"ambientocclusion":false,"textures":{"particle":"#side"},"elements":[
                     {"from":[0,0,0],"to":[16,16,16],"shade":false,
                      "rotation":{"origin":[8,8,8],"axis":"Y","angle":-22.5,"rescale":true},
                      "faces":{"down":{"uv":[0,0,16,16],"texture":"#side","cullface":"down","tintindex":2,"rotation":270},
                               "north":{"texture":"#side","rotation":90.0},"up":{"texture":"#top","cullface":"nonsense"}}},
                     {"from":[-16,0,8],"to":[32,1e1,8],"faces":{"east":{"texture":"#side"}},"comment":[1,2]}]}""",
            })
    void readsWhatVanillaReads(String json) throws Exception {
        assertThat(stream(json)).usingRecursiveComparison().isEqualTo(vanilla(json));
    }

    @ParameterizedTest
    @MethodSource("refused")
    void refusesWhatVanillaRefuses(String json) {
        assertThatExceptionOfType(Exception.class).isThrownBy(() -> vanilla(json));
        assertThatExceptionOfType(Exception.class).isThrownBy(() -> stream(json));
    }

    @ParameterizedTest
    @ValueSource(strings = { "[]", "{\"elements\":[7]}", "{\"parent\":" })
    void malformedModelsFailAsParseErrors(String json) {
        assertThatExceptionOfType(JsonParseException.class).isThrownBy(() -> ModelBlock.deserialize(json));
    }

    @Test
    void aModsOwnSerializerReadsTheModels() throws Exception {
        ModelBlock own = vanilla("{}");
        Index.get()
                .set(null, SERIALIZER, new GsonBuilder()
                                .registerTypeAdapter(ModelBlock.class, (JsonDeserializer<ModelBlock>) (_, _, _) -> own)
                                .create());
        try {
            assertThat(ModelBlock.deserialize(new StringReader("{\"textures\":{}}"))).isSameAs(own);
        } finally {
            Index.get().set(null, SERIALIZER, VANILLA);
        }
    }

    /**
     * Mods lift the 45 degree limit in {@code BlockPart}'s deserializer.
     */
    @Test
    void aChangedPartDeserializerReadsOnlyTheElements() throws Exception {
        String json = """
                      {"parent":"block/block","elements":[{"from":[0,0,0],"rotation":{"angle":30}},{"from":[1,1,1]}],
                       "textures":{"a":"blocks/stone"},"display":{"gui":{"scale":[0.5,0.5,0.5]}}}""";
        BlockPart part = new BlockPart(new Vector3f(), new Vector3f(), Map.of(), null, true);
        List<JsonElement> read = new ArrayList<>();
        Gson changed = new GsonBuilder().registerTypeAdapter(BlockPart.class, (JsonDeserializer<BlockPart>) (tree, _,
                        _) -> {
                    read.add(tree);
                    return part;
                }).create();
        ModelBlock model = ModelReader.stream(new StringReader(json), changed.getAdapter(BlockPart.class));
        assertThat(read).isEqualTo(JsonParser.parseString(json).getAsJsonObject().getAsJsonArray("elements").asList());
        assertThat(model.getElements()).containsExactly(part, part);
        assertThat(model)
                .usingRecursiveComparison()
                .ignoringFields("elements", "gui3d")
                .isEqualTo(vanilla(json.replace("\"elements\"", "\"ignored\"")));
    }

    @Test
    void aMixinInADeserializerIsNoticed() throws ClassNotFoundException {
        assertThat(ModelReader.untouched(Class.forName(BlockPart.class.getName() + "$Deserializer"))).isTrue();
        String name = ModelReaderTest.class.getPackageName() + ".Mixed";
        Annotation merged = Annotation.of(MixinMerged.class.describeConstable().orElseThrow(),
                AnnotationElement.ofString("mixin", "mod.PartMixin"));
        byte[] bytes = ClassFile.of()
                .build(ClassDesc.of(name), type -> type.withMethod("parseAngle", ConstantDescs.MTD_void,
                                ClassFile.ACC_PRIVATE,
                                method -> method.with(RuntimeVisibleAnnotationsAttribute.of(merged))
                                        .withCode(code -> code.return_())));
        assertThat(ModelReader.untouched(Index.get()
                        .defineClass(ModelReaderTest.class.getClassLoader(), name, bytes))).isFalse();
    }

}
