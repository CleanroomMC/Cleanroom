/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.source;

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.About;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Dependency;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Relation;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptors;
import com.cleanroommc.cleanroom.strata.dialect.JsonDialect;
import com.cleanroommc.cleanroom.util.CleanroomLog;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import org.jspecify.annotations.Nullable;

import net.minecraft.util.JsonUtils;
import net.minecraft.util.text.ITextComponent;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * What a pack says about itself, from {@code stratum.json}. A description or an icon it leaves out comes from
 * {@code pack.mcmeta} and {@code pack.png}, which are all an old resource pack has.
 *
 * @param name         null when only {@code pack.mcmeta} describes the pack
 * @param summary      one line, or the whole description of a pack without one
 * @param description  the summary when the pack has nothing longer
 * @param icon         an undecoded image
 * @param dependencies {@code requires} and {@code optional}, in file order
 * @param conflicts    {@code conflicts}, in file order
 */
public record StratumMetadata(@Nullable String name,
        @Nullable String version,
        String summary,
        String description,
        byte @Nullable [] icon,
        List<Dependency> dependencies,
        List<Dependency> conflicts) {

    private static final String PACK_META = "pack.mcmeta";
    private static final String PACK_ICON = "pack.png";

    /**
     * Reads what it can. A missing file is skipped, and a malformed one logs a WARN and counts as missing.
     */
    public static StratumMetadata read(StratumIndex files) {
        ModDescriptor stratum = descriptor(files);
        About about = stratum == null ? null : stratum.about();
        String summary = about == null ? null : about.summary();
        String description = about == null ? null : about.description();
        if (summary == null) {
            summary = description == null ? packDescription(files) : description.lines().findFirst().orElse("");
        }
        List<Dependency> relations = stratum == null ? List.of() : stratum.relations().dependencies();
        byte[] icon = about == null || about.art().icon() == null ? null : file(files, about.art().icon());
        return new StratumMetadata(stratum == null ? null : stratum.name(), stratum == null ? null : stratum.version(),
                summary, description == null ? summary : description, icon == null ? file(files, PACK_ICON) : icon,
                relations.stream().filter(relation -> relation.relation() != Relation.CONFLICTS).toList(),
                relations.stream().filter(relation -> relation.relation() == Relation.CONFLICTS).toList());
    }

    private static @Nullable ModDescriptor descriptor(StratumIndex files) {
        byte[] bytes = file(files, ModDescriptor.STRATUM_FILE);
        if (bytes == null) {
            return null;
        }
        List<String> problems = new ArrayList<>();
        ModDescriptor descriptor = ModDescriptors.parse(bytes, ModDescriptor.STRATUM_FILE, files, problems);
        problems.forEach(CleanroomLog.strata()::warn);
        return descriptor;
    }

    private static String packDescription(StratumIndex files) {
        byte[] bytes = file(files, PACK_META);
        if (bytes == null) {
            return "";
        }
        try {
            JsonElement text = JsonUtils.getJsonObject(JsonUtils.getJsonObject(JsonDialect.parse(bytes), PACK_META),
                    "pack")
                    .get("description");
            ITextComponent description = text == null
                    ? null
                    : ITextComponent.Serializer.jsonToComponent(text.toString());
            return description == null ? "" : description.getFormattedText();
        } catch (IOException | JsonParseException e) {
            CleanroomLog.strata().warn("Couldn't read {} in {}: {}", PACK_META, files, e.toString());
            return "";
        }
    }

    private static byte @Nullable [] file(StratumIndex files, String name) {
        if (!files.has(name)) {
            return null;
        }
        try {
            return files.read(name);
        } catch (IOException e) {
            CleanroomLog.strata().warn("Couldn't read {} in {}: {}", name, files, e.toString());
            return null;
        }
    }

}
