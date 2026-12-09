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

import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import com.cleanroommc.cleanroom.util.FileSchema;
import com.cleanroommc.cleanroom.util.Keyed;
import com.cleanroommc.cleanroom.util.Named;
import com.cleanroommc.vectra.map.objs.Obj2ObjLinkedMap;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jspecify.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * A Cleanroom mod's {@code mod.json}, a stratum's {@code stratum.json} or a library's file under
 * {@value #LIBRARY_DIRECTORY}, read from bytes during the scan.
 *
 * @param stratum  whether the source ships only data and assets, declared by {@code stratum.json}
 * @param java     the minimum Java feature version required by the mod, {@link #DEFAULT_JAVA_VERSION} when left out
 * @param custom   the {@code custom} member, empty when absent
 * @param instance paths relative to the game directory that the mod reads, digested as the instance input
 *                 named by its id
 * @param tamper   {@link Tamper#MODIFIED} or {@link Tamper#NONE} as the scan stores it. A Bansoukou swap is known per
 *                 launch, see {@link SourceScan#tamper(boolean)}
 */
public record ModDescriptor(boolean stratum,
        String id,
        String version,
        String name,
        Kind kind,
        EnabledSide side,
        int java,
        About about,
        Relations relations,
        Compatibility compatibility,
        Code code,
        List<String> instance,
        boolean checkForTamper,
        Tamper tamper,
        JsonObject custom) implements Named, Keyed {

    /**
     * The minimum Java feature version a mod requires when {@code mod.json} leaves {@code java} out.
     */
    public static final int DEFAULT_JAVA_VERSION = CleanroomEnvironment.minimumJavaVersion();
    /**
     * The format of {@code mod.json}, {@code stratum.json} and library files. In {@code stratum.json} it also covers the
     * data and assets beside the file.
     */
    public static final FileSchema SCHEMA = FileSchema.FIRST;
    public static final String MOD_FILE = "mod.json";
    public static final String STRATUM_FILE = "stratum.json";
    /**
     * Holds one {@code .json} file per library the source declares, keyed by the library's Maven key. Name each file after
     * its library, so a jar that shades several keeps every file.
     */
    public static final String LIBRARY_DIRECTORY = "META-INF/cleanroom/libraries/";
    /**
     * Written by the build for a mod with {@code checkForTamper}, the SHA-256 {@link ModDescriptors#digest} computes, in hex.
     * Any other digest starts with its name and a colon, such as {@code v2:}, and a build that doesn't know it skips the
     * check.
     */
    public static final String DIGEST_FILE = "META-INF/cleanroom.digest";
    /**
     * Shared by every descriptor without a {@code custom} member, and only handed out as a copy
     */
    private static final JsonObject NO_CUSTOM = new JsonObject();

    public ModDescriptor {
        custom = custom.isEmpty() ? NO_CUSTOM : custom.deepCopy();
    }

    public ModDescriptor(boolean stratum, String id, String version, String name, Kind kind, EnabledSide side, int java,
            About about, Relations relations, Compatibility compatibility, Code code, List<String> instance,
            boolean checkForTamper, Tamper tamper, String custom) {
        this(stratum, id, version, name, kind, side, java, about, relations, compatibility, code, instance,
                checkForTamper, tamper,
                custom.equals("{}") ? new JsonObject() : JsonParser.parseString(custom).getAsJsonObject());
    }

    /**
     * A mod, library or API whose source holds no descriptor file.
     */
    static ModDescriptor bare(Kind kind, String id, String version, String name, EnabledSide side, About about,
            Relations relations) {
        boolean library = kind == Kind.LIBRARY;
        return new ModDescriptor(false, id, version, name, kind, side, DEFAULT_JAVA_VERSION, about, relations,
                new Compatibility(library ? Network.NONE : Network.FORGE, null, null), new Code(List.of(), List.of(),
                        Entrypoints.NONE, library ? null : PrimerOrder.DEFAULT),
                List.of(), false, Tamper.NONE, new JsonObject());
    }

    @Override
    public JsonObject custom() {
        return custom.deepCopy();
    }

    public ModDescriptor withTamper(Tamper tamper) {
        return with(code.entrypoints(), tamper);
    }

    boolean loadsOn(boolean client) {
        return side == EnabledSide.BOTH || side == (client ? EnabledSide.CLIENT : EnabledSide.SERVER);
    }

    ModDescriptor withVersion(String version) {
        return new ModDescriptor(stratum, id, version, name, kind, side, java, about, relations, compatibility, code,
                instance, checkForTamper, tamper, custom);
    }

    ModDescriptor with(Entrypoints entrypoints, Tamper tamper) {
        return new ModDescriptor(stratum, id, version, name, kind, side, java, about, relations, compatibility,
                new Code(code.mixins, code.accessTransformers, entrypoints, code.primer), instance, checkForTamper,
                tamper, custom);
    }

    public enum Kind {

        MOD,
        LIBRARY,
        API

    }

    public enum EnabledSide {

        BOTH,
        CLIENT,
        SERVER

    }

    public enum Presence {

        /**
         * The connection is refused when the side lacks the mod, or runs a version {@code compatibleSince.network} excludes.
         */
        REQUIRED,
        /**
         * The connection goes ahead, and the side that has the mod logs what the other is missing.
         */
        RECOMMENDED,
        OPTIONAL

    }

    public enum Relation {

        /**
         * The launch fails when the mod is missing or outside the range.
         */
        REQUIRES,
        /**
         * The range is checked only when the mod is present.
         */
        OPTIONAL,
        /**
         * The launch fails when the mod is present inside the range.
         */
        CONFLICTS

    }

    public enum Order {

        AFTER,
        BEFORE,
        NONE

    }

    public enum Tamper {

        NONE,
        /**
         * Bansoukou swapped the jar for a patched copy this launch.
         */
        BANSOUKOU,
        /**
         * The jar's contents don't match the digest its build wrote, or the digest is missing.
         */
        MODIFIED

    }

    /**
     * Each side checks the level of the peer's side, so {@code client} is what a server asks of its clients.
     */
    public record Network(Presence client, Presence server) {

        public static final Network NONE = new Network(Presence.OPTIONAL, Presence.OPTIONAL);
        /**
         * Forge's rule. A server needs its clients to have the mod, and a client may join a server without it.
         */
        public static final Network FORGE = new Network(Presence.REQUIRED, Presence.OPTIONAL);

        public Presence on(boolean client) {
            return client ? this.client : server;
        }

    }

    /**
     * What the mod list shows.
     *
     * @param links   by name, such as {@code homepage} and {@code issues}, in file order
     * @param updates where to look for a newer version
     */
    public record About(@Nullable String summary,
            @Nullable String description,
            @Nullable String license,
            List<Person> authors,
            List<Person> contributors,
            @Nullable String credits,
            Map<String, String> links,
            Art art,
            @Nullable String updates) {

        public About {
            authors = List.copyOf(authors);
            contributors = List.copyOf(contributors);
            links = links.isEmpty()
                    ? Collections.emptyMap()
                    : Collections.unmodifiableMap(new Obj2ObjLinkedMap<>(links).asMap());
        }

    }

    /**
     * @param dependencies {@code requires}, {@code optional} and {@code conflicts}, in file order
     * @param before       mod ids this mod loads before. Only orders, a missing mod is ignored
     * @param after        mod ids this mod loads after. Only orders, a missing mod is ignored
     * @param provides     mod ids this mod also answers to
     */
    public record Relations(List<Dependency> dependencies,
            List<String> before,
            List<String> after,
            List<String> provides) {

        public Relations {
            dependencies = List.copyOf(dependencies);
            before = List.copyOf(before);
            after = List.copyOf(after);
            provides = List.copyOf(provides);
        }

    }

    /**
     * @param network      whether a connection needs the mod on the client and on the server
     * @param networkSince the oldest version of this mod a peer may run, null when both sides must match exactly
     * @param savesSince   the oldest version of this mod whose worlds still load without a prompt, null for every version
     */
    public record Compatibility(Network network, @Nullable String networkSince, @Nullable String savesSince) { }

    /**
     * @param accessTransformers file names under {@code META-INF/}
     * @param primer             when the mod's {@code Primer} starts, null when the descriptor has no {@code primer} member
     */
    public record Code(List<String> mixins,
            List<String> accessTransformers,
            Entrypoints entrypoints,
            @Nullable PrimerOrder primer) {

        public Code {
            mixins = List.copyOf(mixins);
            accessTransformers = List.copyOf(accessTransformers);
        }

    }

    /**
     * The {@code primer} member. Its ids are other mods' ids and order primers only, never mod load order.
     *
     * @param coremodsBefore {@code IFMLLoadingPlugin} classes whose step in the legacy pass this primer starts before
     * @param coremodsAfter  {@code IFMLLoadingPlugin} classes whose step in the legacy pass this primer starts after
     */
    public record PrimerOrder(Stage stage,
            List<String> before,
            List<String> after,
            List<String> coremodsBefore,
            List<String> coremodsAfter) {

        public static final PrimerOrder DEFAULT = new PrimerOrder(Stage.EARLY, List.of(), List.of(), List.of(),
                List.of());

        public PrimerOrder {
            before = List.copyOf(before);
            after = List.copyOf(after);
            coremodsBefore = List.copyOf(coremodsBefore);
            coremodsAfter = List.copyOf(coremodsAfter);
        }

        /**
         * In launch order.
         */
        public enum Stage {

            /**
             * Before the legacy module runs any Forge coremod or tweaker.
             */
            EARLY,
            /**
             * Inside the legacy pass, next to the coremods it names. Chosen by naming any.
             */
            LEGACY,
            /**
             * After the legacy pass, before transformer registration closes.
             */
            LATE

        }

    }

    public record Person(String name, @Nullable String role, @Nullable String link) implements Named { }

    /**
     * @param icon        a path in the source
     * @param item        an item id, drawn where the mod list has no icon
     * @param screenshots paths in the source
     */
    public record Art(@Nullable String icon,
            @Nullable String item,
            @Nullable String banner,
            @Nullable String background,
            List<String> screenshots) {

        public Art {
            screenshots = List.copyOf(screenshots);
        }

    }

    /**
     * @param range {@code *} for every version, else a Maven version range such as {@code [1.2,)}
     * @param side  the side the rule applies on
     * @param order where this mod loads against {@code id}. A conflict never orders
     */
    public record Dependency(Relation relation,
            String id,
            String range,
            @Nullable String reason,
            @Nullable String link,
            EnabledSide side,
            Order order) implements Keyed { }

    /**
     * The source's implementors of {@code Mod}, {@code ClientMod}, {@code ServerMod} and {@code Primer}, by internal
     * name. The scan finds them in the code index, and {@code mod.json} never names them.
     */
    public record Entrypoints(@Nullable String mod,
            @Nullable String client,
            @Nullable String server,
            @Nullable String primer) {

        public static final Entrypoints NONE = new Entrypoints(null, null, null, null);

    }

}
