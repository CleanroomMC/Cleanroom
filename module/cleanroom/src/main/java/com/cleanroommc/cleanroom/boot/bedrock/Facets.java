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

import com.cleanroommc.cleanroom.marshal.Marshal;
import com.cleanroommc.cleanroom.marshal.Marshals;
import com.cleanroommc.cleanroom.util.Keyed;
import com.cleanroommc.cleanroom.util.Named;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Facets {

    private static final Marshal<List<ModInfo>> MOD_INFOS = Marshal.of(new Marshal.Type<>() { });
    private static final Marshal<List<String>> STRINGS = Marshal.of(new Marshal.Type<>() { });

    /**
     * {@code mcmod.info} and {@code @Mod}, or the mod ids Forge gives a few tweakers and coremods without either
     */
    public static final FacetType<List<ModInfo>> FORGE_MOD = new FacetType<>("cleanroom:forge_mod", MOD_INFOS,
            "Forge Mod", 0xFFE8A86B);
    /**
     * The mods Cleanroom's own jar holds, with their versions, written by the build
     */
    public static final FacetType<List<ModInfo>> BUILTIN_MODS = new FacetType<>("cleanroom:builtin_mods", MOD_INFOS,
            "Builtin", 0xFF8FB8DE);
    /**
     * The source's mods depend on FermiumBooter, or its classes use FermiumBooter's API
     */
    public static final FacetType<Boolean> FERMIUMBOOTER_DEPENDENT = new FacetType<>(
            "cleanroom:fermiumbooter_dependent", Marshals.BOOL, "FermiumBooter", 0xFFFFCB6B, true);
    /**
     * The source's mods depend on MixinBooter, or its classes use MixinBooter's API
     */
    public static final FacetType<Boolean> MIXINBOOTER_DEPENDENT = new FacetType<>("cleanroom:mixinbooter_dependent",
            Marshals.BOOL, "MixinBooter", 0xFF89DDFF, true);
    /**
     * {@code mcmod.info}'s bytes, for Forge's own metadata
     */
    public static final FacetType<byte[]> FORGE_METADATA = new FacetType<>("cleanroom:forge_metadata", Marshals.BYTES,
            "Forge Metadata", 0xFF9FB1C6, true);
    /**
     * A Cleanroom mod's {@code mod.json}, or a stratum's {@code stratum.json}
     */
    public static final FacetType<ModDescriptor> MOD = new FacetType<>("cleanroom:mod",
            Marshal.record(ModDescriptor.class), "Mod", 0xFF7CD4E8);
    /**
     * The files under {@code META-INF/cleanroom/libraries/}, each a library the source ships, shades or describes
     */
    public static final FacetType<List<LibraryFile>> LIBRARIES = new FacetType<>("cleanroom:libraries",
            Marshal.of(new Marshal.Type<>() { }), "Libraries", 0xFF9FB1C6);
    /**
     * What is wrong with the source's {@code mod.json} or {@code stratum.json}, or with its entrypoints
     */
    static final FacetType<List<String>> MOD_PROBLEMS = new FacetType<>("cleanroom:mod_problems", STRINGS, "Problems",
            0xFFF07178, true);
    /**
     * {@code CRL} in the manifest's {@code ModType} list, which marked a Cleanroom mod before {@code mod.json}. Such a mod
     * keeps Forge's metadata, see {@link SourceScan#cleanroomMod()}
     */
    public static final FacetType<Boolean> PRE_BEDROCK_MOD = new FacetType<>("cleanroom:pre_bedrock_mod", Marshals.BOOL,
            "Legacy Mod", 0xFFD4A373);
    /**
     * The types and members a source with a {@code mod.json} uses outside itself and the JDK
     */
    static final FacetType<List<OutsideUse>> OUTSIDE_USES = new FacetType<>("cleanroom:outside_uses",
            Marshal.of(new Marshal.Type<>() { }), "Outside Uses", 0xFF9FB1C6, true);
    /**
     * {@code MixinConfigs}, {@code MixinConnector}, or Mixin's tweaker as {@code TweakClass}
     */
    public static final FacetType<MixinContainer> MIXIN_CONTAINER = new FacetType<>("cleanroom:mixin_container",
            Marshal.record(MixinContainer.class), "Mixins", 0xFFC792EA);
    /**
     * The files {@code FMLAT} names under {@code META-INF/}, by entry name
     */
    public static final FacetType<Map<String, String>> ACCESS_TRANSFORMERS = new FacetType<>(
            "cleanroom:access_transformers", Marshal.of(new Marshal.Type<>() { }), "AT", 0xFFF78C6C);
    /**
     * The namespaces under {@code assets/}
     */
    public static final FacetType<Set<String>> ASSETS = new FacetType<>("cleanroom:assets", STRINGS.xmap(Set::copyOf,
                    List::copyOf),
            "Assets", 0xFF7BD389);
    /**
     * Classes written in Scala 2.13 or 3, or Scala 3's {@code .tasty} files
     */
    public static final FacetType<Boolean> SCALA_MODERN = new FacetType<>("cleanroom:scala_modern", Marshals.BOOL,
            "Scala 3", 0xFFFF5370);
    /**
     * Classes written in Scala 2.11
     */
    public static final FacetType<Boolean> SCALA_LEGACY = new FacetType<>("cleanroom:scala_legacy", Marshals.BOOL,
            "Scala 2.11", 0xFFF07178);
    /**
     * Java classes that call into Scala 2 mods
     */
    public static final FacetType<Boolean> SCALA_LINKED = new FacetType<>("cleanroom:scala_linked", Marshals.BOOL,
            "Scala Linked", 0xFFF07178, true);
    /**
     * Java classes that imported Scala or akka by accident, fully covered by Cleanroom's shims
     */
    public static final FacetType<Boolean> SCALA_SHIM = new FacetType<>("cleanroom:scala_shim", Marshals.BOOL,
            "Scala Shim", 0xFFF07178, true);
    /**
     * Classes that reference Typesafe Config, which Forge used to ship alongside Scala
     */
    public static final FacetType<Boolean> SCALA_CONFIG = new FacetType<>("cleanroom:scala_config", Marshals.BOOL,
            "Scala Config", 0xFFF07178, true);
    /**
     * A stratum or a Cleanroom mod, whose {@code data/} and {@code assets/} trees Strata reads
     */
    public static final FacetType<Boolean> STRATA_PACK = new FacetType<>("cleanroom:strata_pack", Marshals.BOOL,
            "Strata", 0xFF8FC1FF);
    /**
     * Every built-in facet in display order.
     */
    public static final List<FacetType<?>> ALL = List.of(FORGE_MOD, MOD, BUILTIN_MODS, PRE_BEDROCK_MOD, STRATA_PACK,
            ASSETS, MIXIN_CONTAINER, ACCESS_TRANSFORMERS, LIBRARIES, FERMIUMBOOTER_DEPENDENT, MIXINBOOTER_DEPENDENT,
            SCALA_LEGACY, SCALA_MODERN, FORGE_METADATA, MOD_PROBLEMS, OUTSIDE_USES, SCALA_LINKED, SCALA_SHIM,
            SCALA_CONFIG);

    private Facets() { }

    /**
     * {@code @Mod}'s name and version win over {@code mcmod.info}'s.
     *
     * @param dependencies the mod ids it names in {@code mcmod.info} or {@code @Mod}, without versions
     * @param modClass     the class carrying {@code @Mod}, null when only {@code mcmod.info} names the mod
     * @param rules        the dependency string Forge sorts and checks the mod by, with its version ranges, such as
     *                     {@code required-after:jei@[4.16,);before:foo}. Built from {@code mcmod.info} when Forge
     *                     reads its dependency information instead of {@code @Mod}'s. Null when only
     *                     {@code mcmod.info} names the mod and gives no dependency information
     * @param minecraft    {@code acceptedMinecraftVersions}, null when the mod accepts any
     * @param side         from {@code clientSideOnly} and {@code serverSideOnly}. A mod setting both stays
     *                     {@link ModDescriptor.EnabledSide#BOTH}, and Forge fails it when it builds the container
     */
    public record ModInfo(String id,
            String name,
            @Nullable String version,
            List<String> dependencies,
            @Nullable String modClass,
            @Nullable String rules,
            @Nullable String minecraft,
            ModDescriptor.EnabledSide side) implements Named, Keyed {

        public ModInfo(String id, String name, @Nullable String version, List<String> dependencies,
                @Nullable String modClass) {
            this(id, name, version, dependencies, modClass, null, null, ModDescriptor.EnabledSide.BOTH);
        }

    }

    public record MixinContainer(List<String> configs, @Nullable String connector) { }

    /**
     * @param requiredBy the mod ids and library keys that request the library in place of the source's mods, empty
     *                   to leave it to the source
     */
    public record LibraryFile(ModDescriptor library, List<String> requiredBy) { }

    /**
     * A type, or a member when {@code name} is set. String literals and annotation strings, such as a Mixin's string
     * target, don't count.
     *
     * @param type  the internal name of the type, or of the one the member is reached through, which may only inherit it
     * @param users the first few classes that use it, by their place in the source's {@link SourceScan#classes()}
     * @param count how many classes use it
     */
    record OutsideUse(String type, @Nullable String name, @Nullable String descriptor, List<Integer> users, int count)
    { }

}
