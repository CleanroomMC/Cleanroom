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

import com.cleanroommc.cleanroom.boot.bedrock.DeclaredMods;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.About;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Art;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Code;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Compatibility;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Dependency;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.EnabledSide;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Entrypoints;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Kind;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Network;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Order;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Person;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.PrimerOrder;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Relation;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Relations;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Tamper;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;

import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;
import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.ModMetadata;
import net.minecraftforge.fml.common.versioning.ArtifactVersion;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Every mod's metadata in one shape, and where each mod stands. A Cleanroom mod and a stratum answer with their
 * {@code mod.json} or {@code stratum.json}, a Forge mod with what {@code @Mod} and {@code mcmod.info} hold, and a
 * built-in mod with Cleanroom's own table.
 * <p>
 * Each descriptor's {@link ModDescriptor#tamper()} is this launch's, so it also says when Bansoukou patched the mod.
 * <p>
 * {@link #get}, {@link #isLoaded}, {@link #all}, {@link #source} and {@link #owner} answer from the first line of a
 * participant or coremod, because Bedrock declares every mod before a class loads. Once Forge has built the containers,
 * they answer from those, so a mod Forge drops or a container a coremod injects is seen too. {@link #active} and
 * {@link #mod} answer null until containers exist.
 * <p>
 * Implement {@link Mod} for shared setup, {@link ClientMod} for the physical client or {@link ServerMod}
 * for a dedicated server. Register {@link Milestone} listeners through {@link ModSetup#lifecycle} before
 * the entrypoint's setup method returns.
 */
public final class Mods {

    private static final Obj2ObjMap<ModContainer, ModHandle> HANDLES = Obj2ObjMap.concurrentIdentity();

    /**
     * Set once Forge's containers exist. Until then nothing here touches {@link ModLoading} or {@link ForgeLifecycle},
     * since mixin plugins ask before Forge's transformers are registered, and linking those classes that early loads
     * Forge's exceptions without their client-only members stripped.
     */
    static volatile boolean identified;

    private Mods() { }

    /**
     * @param id a mod id, or an id a Cleanroom mod {@code provides}
     * @return null when no mod answers to the id
     */
    public static @Nullable ModDescriptor get(String id) {
        if (identified) {
            ModContainer container = ModLoading.container(id);
            return container == null ? null : descriptor(container);
        }
        DeclaredMods declared = declared();
        return declared == null ? null : declared.get(id);
    }

    /**
     * Whether a mod answers to the id and is loaded, false for null.
     */
    public static boolean isLoaded(@Nullable String id) {
        if (id == null) {
            return false;
        }
        if (identified) {
            return ModLoading.container(id) != null;
        }
        DeclaredMods declared = declared();
        return declared != null && declared.isLoaded(id);
    }

    /**
     * @param range a Maven version range such as {@code [1.2,2.0)}, or an exact version
     * @return whether the mod is loaded and its version is in range, false when the range can't be read
     */
    public static boolean isLoaded(String id, String range) {
        ModDescriptor mod = get(id);
        return mod != null && isLoaded(id) && inRange(mod.version(), range);
    }

    /**
     * @param key a Maven key, {@code group:name} or {@code group:name:classifier}
     * @return the library's descriptor, or that of the mod that is the library. Null when no source holds it
     */
    public static @Nullable ModDescriptor library(String key) {
        if (identified) {
            ModContainer container = ModLoading.library(key);
            return container == null ? null : descriptor(container);
        }
        DeclaredMods declared = declared();
        return declared == null ? null : declared.library(key);
    }

    public static boolean hasLibrary(String key) {
        return library(key) != null;
    }

    /**
     * @param range a Maven version range such as {@code [1.2,2.0)}, or an exact version
     * @return whether the library is present and its version is in range, false when the range can't be read
     */
    public static boolean hasLibrary(String key, String range) {
        ModDescriptor library = library(key);
        return library != null && inRange(library.version(), range);
    }

    /**
     * Every library by its Maven key, with the mods that are libraries too.
     */
    public static Map<String, ModDescriptor> libraries() {
        DeclaredMods declared = declared();
        if (declared == null) {
            return Map.of();
        }
        Obj2ObjOrderedMap<String, ModDescriptor> out = Obj2ObjMap.linked();
        declared.libraries().keyStream().forEach(key -> {
            ModDescriptor library = library(key);
            if (library != null) {
                out.put(key, library);
            }
        });
        return Collections.unmodifiableMap(out.asMap());
    }

    /**
     * The loaded mods in load order, each once. Libraries are not mods.
     */
    public static List<ModDescriptor> all() {
        if (identified) {
            DeclaredMods declared = declared();
            return ModLoading.mods()
                    .stream()
                    .filter(mod -> isLoaded(mod.getModId()))
                    .filter(mod -> declared == null || declared.library(mod.getModId()) == null)
                    .map(Mods::descriptor)
                    .toList();
        }
        DeclaredMods declared = declared();
        return declared == null ? List.of() : declared.all();
    }

    /**
     * The loaded mods' ids, in load order.
     */
    public static Set<String> ids() {
        return all().stream().map(ModDescriptor::id).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * The source that holds the mod. A built-in mod answers with Cleanroom's own.
     */
    public static @Nullable SourceScan source(String id) {
        DeclaredMods declared = declared();
        SourceScan scan = declared == null ? null : declared.source(id);
        if (scan != null || !identified) {
            return scan;
        }
        ModContainer container = ModLoading.container(id);
        SourceIndex index = SourceIndex.current();
        return container == null || container.getSource() == null || index == null
                ? null
                : index.source(container.getSource().toPath());
    }

    /**
     * The mod whose source holds the class.
     *
     * @return null for Minecraft's, Forge's and Cleanroom's classes, and for a library's
     */
    public static @Nullable ModDescriptor owner(Class<?> type) {
        return owner(type.getName());
    }

    /**
     * @param className binary or internal name
     */
    public static @Nullable ModDescriptor owner(String className) {
        SourceIndex index = SourceIndex.current();
        return index == null ? null : index.owner(className.replace('.', '/'));
    }

    /**
     * The mod whose event runs now, else the first mod on the stack.
     */
    public static @Nullable ModHandle active() {
        ForgeLifecycle lifecycle = identified ? ForgeLifecycle.current() : null;
        ModContainer mod = lifecycle == null ? null : lifecycle.activeMod();
        return mod == null ? null : handle(mod);
    }

    /**
     * @param id a mod id, or an id a Cleanroom mod {@code provides}
     * @return null before containers exist, or when no container answers to the id
     */
    public static @Nullable ModHandle mod(String id) {
        ModContainer container = identified ? ModLoading.container(id) : null;
        return container == null ? null : handle(container);
    }

    /**
     * Whether the milestone was reached at least once this launch.
     */
    public static boolean reached(Milestone<?> milestone) {
        ForgeLifecycle lifecycle = identified ? ForgeLifecycle.current() : null;
        return lifecycle != null && lifecycle.scheduler().reached(milestone);
    }

    static boolean inRange(String version, String range) {
        if (range.equals("*") || range.equals(version)) {
            return true;
        }
        DefaultArtifactVersion actual = new DefaultArtifactVersion(version);
        // Maven reads a bare version as a recommendation, which every version satisfies
        if (!range.startsWith("[") && !range.startsWith("(")) {
            return new DefaultArtifactVersion(range).compareTo(actual) == 0;
        }
        try {
            return VersionRange.createFromVersionSpec(range).containsVersion(actual);
        } catch (InvalidVersionSpecificationException e) {
            return false;
        }
    }

    static ModHandle handle(ModContainer container) {
        return HANDLES.computeIfAbsent(container,
                mod -> mod instanceof CleanroomModContainer ? new ModHandle(mod) : new LegacyModHandle(mod));
    }

    /**
     * A Cleanroom mod's declared descriptor. Any other mod's is derived from its live container, since Forge resolves its
     * version and fills in metadata after Bedrock reads it.
     */
    static ModDescriptor descriptor(ModContainer mod) {
        DeclaredMods declared = declared();
        ModDescriptor known = declared == null ? null : declared.get(mod.getModId());
        if (mod instanceof CleanroomModContainer && known != null && known.id().equals(mod.getModId())) {
            return known;
        }
        if (mod instanceof LibraryContainer library) {
            return library.descriptor();
        }
        SourceIndex index = SourceIndex.current();
        File source = mod.getSource();
        SourceScan scan = index == null || source == null ? null : index.source(source.toPath());
        Tamper tamper = scan == null ? Tamper.NONE : scan.tamper(index.development());
        return mod instanceof CleanroomModContainer container
                ? container.descriptor().withTamper(tamper)
                : forge(mod, tamper);
    }

    private static @Nullable DeclaredMods declared() {
        SourceIndex index = SourceIndex.current();
        return index == null ? null : index.mods();
    }

    private static ModDescriptor forge(ModContainer mod, Tamper tamper) {
        ModMetadata meta = mod.getMetadata();
        Map<String, String> custom = mod.getCustomModProperties();
        Map<String, String> properties = custom == null ? new HashMap<>() : new HashMap<>(custom);
        if (meta != null) {
            meta.modProperties.forEach((key, value) -> {
                if (value != null && !value.isBlank()) {
                    properties.put(key, value);
                }
            });
        }
        String icon = properties.get("iconFile");
        Obj2ObjOrderedMap<String, String> links = Obj2ObjMap.linked();
        if (meta != null && text(meta.url) != null) {
            links.put("homepage", meta.url);
        }
        if (properties.get("issueTrackerUrl") != null) {
            links.put("issues", properties.get("issueTrackerUrl"));
        }
        List<Dependency> dependencies = new ArrayList<>();
        for (ArtifactVersion required : mod.getRequirements()) {
            String range = required.getRangeString();
            dependencies.add(new Dependency(Relation.REQUIRES, required.getLabel(),
                    range == null || range.equals("any") ? "*" : range, null, null, EnabledSide.BOTH, Order.NONE));
        }
        About about = new About(null, meta == null ? null : text(meta.description), properties.get("license"),
                meta == null || meta.authorList == null
                        ? List.of()
                        : meta.authorList.stream().map(name -> new Person(name, null, null)).toList(),
                List.of(), meta == null ? null : text(meta.credits), links.asMap(), new Art(icon,
                        properties.get("iconItem"), meta == null ? null : text(meta.logoFile),
                        properties.get("backgroundFile"),
                        meta == null || meta.screenshots == null ? List.of() : List.of(meta.screenshots)),
                meta == null ? null : text(meta.updateJSON));
        return new ModDescriptor(false, mod.getModId(), mod.getVersion() == null ? "" : mod.getVersion(),
                mod.getName() == null ? mod.getModId() : mod.getName(), Kind.MOD, EnabledSide.BOTH,
                ModDescriptor.DEFAULT_JAVA_VERSION, about, new Relations(dependencies, labels(mod.getDependants()),
                        labels(mod.getDependencies()), List.of()),
                new Compatibility(Network.FORGE, null, null), new Code(List.of(), List.of(), Entrypoints.NONE,
                        PrimerOrder.DEFAULT),
                List.of(), false, tamper, "{}");
    }

    /**
     * {@code mcmod.info} fields may be null or empty when a mod sets them so.
     */
    private static @Nullable String text(@Nullable String value) {
        return value == null || value.isEmpty() ? null : value;
    }

    private static List<String> labels(List<ArtifactVersion> versions) {
        return versions.stream().map(ArtifactVersion::getLabel).toList();
    }

}
