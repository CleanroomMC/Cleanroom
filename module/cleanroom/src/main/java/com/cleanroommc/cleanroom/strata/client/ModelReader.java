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
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.JsonSyntaxException;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.jspecify.annotations.Nullable;

import net.minecraft.client.renderer.block.model.BlockFaceUV;
import net.minecraft.client.renderer.block.model.BlockPart;
import net.minecraft.client.renderer.block.model.BlockPartFace;
import net.minecraft.client.renderer.block.model.BlockPartRotation;
import net.minecraft.client.renderer.block.model.ItemCameraTransforms;
import net.minecraft.client.renderer.block.model.ItemOverride;
import net.minecraft.client.renderer.block.model.ItemTransformVec3f;
import net.minecraft.client.renderer.block.model.ModelBlock;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.MathHelper;
import org.lwjgl.util.vector.Vector3f;

import java.io.IOException;
import java.io.Reader;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Reads vanilla's JSON models straight from the token stream, with the rules of vanilla's deserializers and no
 * {@code JsonElement} tree in between.
 * <p>
 * Mods extend the format by replacing {@code ModelBlock}'s serializer or by changing a deserializer with a mixin. Their
 * serializer then reads the models, or only the elements when {@code BlockPart}'s deserializer is the one changed.
 * <p>
 * {@code -Dcleanroom.models.streaming=false} reads them through vanilla's deserializers instead.
 */
public final class ModelReader {

    private static final boolean STREAMING = !"false".equalsIgnoreCase(
            System.getProperty("cleanroom.models.streaming"));
    private static final String MIXIN_MERGED = "org.spongepowered.asm.mixin.transformer.meta.MixinMerged";

    private static @Nullable Gson vanilla;

    private ModelReader() { }

    /**
     * Marks the serializer {@code ModelBlock} builds, the only one the stream stands in for.
     */
    public static void vanilla(Gson serializer) {
        vanilla = serializer;
    }

    /**
     * Reads a model, through {@code gson}'s deserializers when a mod changed them or streaming is off.
     */
    public static ModelBlock read(Reader reader, Gson gson) throws IOException {
        if (!STREAMING || gson != vanilla || !Deserializers.UNTOUCHED) {
            return DirectJson.of(gson).read(reader, ModelBlock.class);
        }
        return stream(reader, Deserializers.PART_UNTOUCHED ? null : gson.getAdapter(BlockPart.class));
    }

    /**
     * Whether no mixin injects into or overwrites a method of {@code type}.
     */
    static boolean untouched(Class<?> type) {
        for (Method method : type.getDeclaredMethods()) {
            for (Annotation annotation : method.getDeclaredAnnotations()) {
                if (annotation.annotationType().getName().equals(MIXIN_MERGED)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * @param parts reads each element, null to stream them too
     */
    static ModelBlock stream(Reader reader, @Nullable TypeAdapter<BlockPart> parts) throws IOException {
        JsonReader in = new JsonReader(reader);
        in.setStrictness(Strictness.LEGACY_STRICT);
        try {
            return model(in, parts);
        } catch (IllegalStateException | NumberFormatException e) {
            // A value of another JSON type than the reader asked for
            throw new JsonSyntaxException(e);
        }
    }

    /**
     * Any primitive, as {@code JsonUtils.getString} takes it.
     */
    static String string(JsonReader in, String name) throws IOException {
        return switch (in.peek()) {
            case STRING, NUMBER -> in.nextString();
            case BOOLEAN -> String.valueOf(in.nextBoolean());
            default ->
                    throw new JsonSyntaxException("Expected " + name + " to be a string, was " + in.peek() + " "
                                    + in.getPath());
        };
    }

    /**
     * Any primitive, as {@code JsonUtils.getBoolean} takes it.
     */
    static boolean bool(JsonReader in, String name) throws IOException {
        return switch (in.peek()) {
            case BOOLEAN -> in.nextBoolean();
            case STRING, NUMBER -> Boolean.parseBoolean(in.nextString());
            default ->
                    throw new JsonSyntaxException("Expected " + name + " to be a Boolean, was " + in.peek() + " "
                                    + in.getPath());
        };
    }

    /**
     * A JSON number, parsed as Gson's {@code LazilyParsedNumber} parses it.
     */
    static float number(JsonReader in, String name) throws IOException {
        if (in.peek() != JsonToken.NUMBER) {
            throw new JsonSyntaxException("Expected " + name + " to be a Float, was " + in.peek() + " " + in.getPath());
        }
        return Float.parseFloat(in.nextString());
    }

    static int integer(JsonReader in, String name) throws IOException {
        if (in.peek() != JsonToken.NUMBER) {
            throw new JsonSyntaxException("Expected " + name + " to be a Int, was " + in.peek() + " " + in.getPath());
        }
        String value = in.nextString();
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException notInt) {
            try {
                return (int) Long.parseLong(value);
            } catch (NumberFormatException notLong) {
                return new BigDecimal(value).intValue();
            }
        }
    }

    private static ModelBlock model(JsonReader in, @Nullable TypeAdapter<BlockPart> parts) throws IOException {
        List<BlockPart> elements = new ArrayList<>();
        String parent = "";
        Map<String, String> textures = new HashMap<>();
        boolean ambientOcclusion = true;
        ItemCameraTransforms display = ItemCameraTransforms.DEFAULT;
        List<ItemOverride> overrides = new ArrayList<>();
        in.beginObject();
        while (in.hasNext()) {
            switch (in.nextName()) {
                case "elements" -> {
                    elements.clear();
                    expect(in, JsonToken.BEGIN_ARRAY, "elements");
                    in.beginArray();
                    while (in.hasNext()) {
                        elements.add(parts == null ? part(in) : parts.read(in));
                    }
                    in.endArray();
                }
                case "parent" -> parent = string(in, "parent");
                case "textures" -> {
                    textures.clear();
                    in.beginObject();
                    while (in.hasNext()) {
                        String name = in.nextName();
                        textures.put(name, string(in, name));
                    }
                    in.endObject();
                }
                case "ambientocclusion" -> ambientOcclusion = bool(in, "ambientocclusion");
                case "display" -> display = display(in);
                case "overrides" -> {
                    overrides.clear();
                    expect(in, JsonToken.BEGIN_ARRAY, "overrides");
                    in.beginArray();
                    while (in.hasNext()) {
                        overrides.add(override(in));
                    }
                    in.endArray();
                }
                default -> in.skipValue();
            }
        }
        in.endObject();
        return new ModelBlock(parent.isEmpty() ? null : new ResourceLocation(parent), elements, textures,
                ambientOcclusion, true, display, overrides);
    }

    private static BlockPart part(JsonReader in) throws IOException {
        Vector3f from = null;
        Vector3f to = null;
        BlockPartRotation rotation = null;
        Map<EnumFacing, BlockPartFace> faces = null;
        boolean shade = true;
        in.beginObject();
        while (in.hasNext()) {
            switch (in.nextName()) {
                case "from" -> from = vector(in, "from");
                case "to" -> to = vector(in, "to");
                case "rotation" -> rotation = rotation(in);
                case "faces" -> faces = faces(in);
                case "shade" -> {
                    if (in.peek() != JsonToken.BOOLEAN) {
                        throw new JsonParseException("Expected shade to be a Boolean");
                    }
                    shade = in.nextBoolean();
                }
                default -> in.skipValue();
            }
        }
        in.endObject();
        bounded(required(from, "from", "a JsonArray"), "from");
        bounded(required(to, "to", "a JsonArray"), "to");
        if (required(faces, "faces", "a JsonObject").isEmpty()) {
            throw new JsonParseException("Expected between 1 and 6 unique faces, got 0");
        }
        return new BlockPart(from, to, faces, rotation, shade);
    }

    private static void bounded(Vector3f position, String name) {
        if (position.x < -16
                || position.y < -16
                || position.z < -16
                || position.x > 32
                || position.y > 32
                || position.z > 32) {
            throw new JsonParseException("'" + name + "' specifier exceeds the allowed boundaries: " + position);
        }
    }

    private static BlockPartRotation rotation(JsonReader in) throws IOException {
        Vector3f origin = null;
        String axis = null;
        Float angle = null;
        boolean rescale = false;
        expect(in, JsonToken.BEGIN_OBJECT, "rotation");
        in.beginObject();
        while (in.hasNext()) {
            switch (in.nextName()) {
                case "origin" -> origin = vector(in, "origin");
                case "axis" -> axis = string(in, "axis");
                case "angle" -> angle = number(in, "angle");
                case "rescale" -> rescale = bool(in, "rescale");
                default -> in.skipValue();
            }
        }
        in.endObject();
        required(origin, "origin", "a JsonArray").scale(0.0625F);
        EnumFacing.Axis parsed = EnumFacing.Axis.byName(required(axis, "axis", "a string").toLowerCase(Locale.ROOT));
        if (parsed == null) {
            throw new JsonParseException("Invalid rotation axis: " + axis);
        }
        float degrees = required(angle, "angle", "a Float");
        if (degrees != 0 && MathHelper.abs(degrees) != 22.5F && MathHelper.abs(degrees) != 45) {
            throw new JsonParseException("Invalid rotation " + degrees + " found, only -45/-22.5/0/22.5/45 allowed");
        }
        return new BlockPartRotation(origin, parsed, degrees, rescale);
    }

    private static Map<EnumFacing, BlockPartFace> faces(JsonReader in) throws IOException {
        Map<EnumFacing, BlockPartFace> faces = new EnumMap<>(EnumFacing.class);
        expect(in, JsonToken.BEGIN_OBJECT, "faces");
        in.beginObject();
        while (in.hasNext()) {
            String name = in.nextName();
            EnumFacing facing = EnumFacing.byName(name);
            if (facing == null) {
                throw new JsonParseException("Unknown facing: " + name);
            }
            faces.put(facing, face(in));
        }
        in.endObject();
        return faces;
    }

    private static BlockPartFace face(JsonReader in) throws IOException {
        String cullFace = "";
        int tintIndex = -1;
        String texture = null;
        float[] uv = null;
        int rotation = 0;
        in.beginObject();
        while (in.hasNext()) {
            switch (in.nextName()) {
                case "cullface" -> cullFace = string(in, "cullface");
                case "tintindex" -> tintIndex = integer(in, "tintindex");
                case "texture" -> texture = string(in, "texture");
                case "uv" -> uv = numbers(in, "uv", 4);
                case "rotation" -> rotation = integer(in, "rotation");
                default -> in.skipValue();
            }
        }
        in.endObject();
        if (rotation < 0 || rotation % 90 != 0 || rotation / 90 > 3) {
            throw new JsonParseException("Invalid rotation " + rotation + " found, only 0/90/180/270 allowed");
        }
        return new BlockPartFace(EnumFacing.byName(cullFace), tintIndex, required(texture, "texture", "a string"),
                new BlockFaceUV(uv, rotation));
    }

    private static ItemCameraTransforms display(JsonReader in) throws IOException {
        ItemTransformVec3f thirdRight = ItemTransformVec3f.DEFAULT;
        ItemTransformVec3f thirdLeft = ItemTransformVec3f.DEFAULT;
        ItemTransformVec3f firstRight = ItemTransformVec3f.DEFAULT;
        ItemTransformVec3f firstLeft = ItemTransformVec3f.DEFAULT;
        ItemTransformVec3f head = ItemTransformVec3f.DEFAULT;
        ItemTransformVec3f gui = ItemTransformVec3f.DEFAULT;
        ItemTransformVec3f ground = ItemTransformVec3f.DEFAULT;
        ItemTransformVec3f fixed = ItemTransformVec3f.DEFAULT;
        expect(in, JsonToken.BEGIN_OBJECT, "display");
        in.beginObject();
        while (in.hasNext()) {
            switch (in.nextName()) {
                case "thirdperson_righthand" -> thirdRight = transform(in);
                case "thirdperson_lefthand" -> thirdLeft = transform(in);
                case "firstperson_righthand" -> firstRight = transform(in);
                case "firstperson_lefthand" -> firstLeft = transform(in);
                case "head" -> head = transform(in);
                case "gui" -> gui = transform(in);
                case "ground" -> ground = transform(in);
                case "fixed" -> fixed = transform(in);
                default -> in.skipValue();
            }
        }
        in.endObject();
        // A missing left hand mirrors the right
        return new ItemCameraTransforms(thirdLeft == ItemTransformVec3f.DEFAULT ? thirdRight : thirdLeft, thirdRight,
                firstLeft == ItemTransformVec3f.DEFAULT ? firstRight : firstLeft, firstRight, head, gui, ground, fixed);
    }

    private static ItemTransformVec3f transform(JsonReader in) throws IOException {
        Vector3f rotation = null;
        Vector3f translation = null;
        Vector3f scale = null;
        in.beginObject();
        while (in.hasNext()) {
            switch (in.nextName()) {
                case "rotation" -> rotation = vector(in, "rotation");
                case "translation" -> translation = vector(in, "translation");
                case "scale" -> scale = vector(in, "scale");
                default -> in.skipValue();
            }
        }
        in.endObject();
        if (rotation == null) {
            rotation = new Vector3f();
        }
        if (translation == null) {
            translation = new Vector3f();
        }
        translation.scale(0.0625F);
        translation.set(MathHelper.clamp(translation.x, -5.0F, 5.0F), MathHelper.clamp(translation.y, -5.0F, 5.0F),
                MathHelper.clamp(translation.z, -5.0F, 5.0F));
        if (scale == null) {
            scale = new Vector3f(1, 1, 1);
        }
        scale.set(MathHelper.clamp(scale.x, -4.0F, 4.0F), MathHelper.clamp(scale.y, -4.0F, 4.0F), MathHelper.clamp(
                        scale.z, -4.0F, 4.0F));
        return new ItemTransformVec3f(rotation, translation, scale);
    }

    private static ItemOverride override(JsonReader in) throws IOException {
        String model = null;
        Map<ResourceLocation, Float> predicate = null;
        in.beginObject();
        while (in.hasNext()) {
            switch (in.nextName()) {
                case "model" -> model = string(in, "model");
                case "predicate" -> {
                    predicate = Obj2ObjMap.<ResourceLocation, Float>create().asMap();
                    expect(in, JsonToken.BEGIN_OBJECT, "predicate");
                    in.beginObject();
                    while (in.hasNext()) {
                        String name = in.nextName();
                        predicate.put(new ResourceLocation(name), number(in, name));
                    }
                    in.endObject();
                }
                default -> in.skipValue();
            }
        }
        in.endObject();
        ResourceLocation location = new ResourceLocation(required(model, "model", "a string"));
        return new ItemOverride(location, required(predicate, "predicate", "a JsonObject"));
    }

    private static Vector3f vector(JsonReader in, String name) throws IOException {
        float[] values = numbers(in, name, 3);
        return new Vector3f(values[0], values[1], values[2]);
    }

    private static float[] numbers(JsonReader in, String name, int count) throws IOException {
        expect(in, JsonToken.BEGIN_ARRAY, name);
        float[] values = new float[count];
        int found = 0;
        in.beginArray();
        while (in.hasNext()) {
            if (found < count) {
                values[found] = number(in, name + "[" + found + "]");
            } else {
                in.skipValue();
            }
            found++;
        }
        in.endArray();
        if (found != count) {
            throw new JsonParseException("Expected " + count + " " + name + " values, found: " + found);
        }
        return values;
    }

    private static void expect(JsonReader in, JsonToken token, String name) throws IOException {
        if (in.peek() != token) {
            throw new JsonSyntaxException("Expected " + name + " to be " + token + ", was " + in.peek() + " "
                            + in.getPath());
        }
    }

    private static <T> T required(@Nullable T value, String name, String kind) {
        if (value == null) {
            throw new JsonSyntaxException("Missing " + name + ", expected to find " + kind);
        }
        return value;
    }

    /**
     * Checked once, at the first model, when every mixin is in.
     */
    private static final class Deserializers {

        static final boolean PART_UNTOUCHED = untouched(of(BlockPart.class));
        static final boolean UNTOUCHED = Stream.of(ModelBlock.class, BlockPartFace.class, BlockFaceUV.class,
                ItemTransformVec3f.class, ItemCameraTransforms.class, ItemOverride.class)
                .allMatch(type -> untouched(of(type)));

        private static Class<?> of(Class<?> type) {
            try {
                return Class.forName(type.getName() + "$Deserializer");
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
        }

    }

}
