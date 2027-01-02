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

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Dependency;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.EnabledSide;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.Relation;
import com.cleanroommc.cleanroom.boot.bedrock.Source.Origin;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjSortedMap;
import com.cleanroommc.vectra.api.multimap.objs.Obj2ObjMultimap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.apache.maven.artifact.versioning.ComparableVersion;
import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Picks which sources load.
 * <ol>
 *     <li>Sources for the other side drop, as Forge left them off the classpath. A mod that ships a client jar and a
 *         server jar under one mod id or key is then no duplicate.</li>
 *     <li>A Jar-in-Jar entry that is a mod, a Forge mod, a coremod or a tweaker is refused.</li>
 *     <li>Rounds keep one source per {@code Maven-Artifact} key, then one per mod id. Each keeps the newest version
 *         every range accepts, from the sidecars' {@code Version-Range} and the mods' {@code requires} and
 *         {@code optional}. A game source always keeps its key, and a top-level source beats a nested one at equal
 *         versions.</li>
 * </ol>
 * Only sources whose ancestors all survive compete in a round, and rounds repeat until the survivors stop changing.
 * When a parent is removed in a later round, its nested jars are removed and the remaining versions are reconsidered.
 */
final class SourceSelect {

    private final List<SourceScan> scans;
    private final boolean client;
    private final Obj2ObjMap<Source, SourceScan> copies;
    private final Requesters requesters;

    private SourceSelect(List<SourceScan> scans, boolean client, Obj2ObjMap<Source, SourceScan> copies,
            Requesters requesters) {
        this.scans = scans;
        this.client = client;
        this.copies = copies;
        this.requesters = requesters;
    }

    /**
     * @param copies   each top-level jar that holds a nested jar's bytes, with that nested jar, whose identity it takes
     * @param problems joined by every refused Jar-in-Jar entry, every mod id more than one top-level source holds, and
     *                 every key or mod id no version fits
     */
    static List<SourceScan> select(List<SourceScan> scans, boolean client, Obj2ObjMap<Source, SourceScan> copies,
            Requesters requesters, List<String> problems) {
        return new SourceSelect(scans, client, copies, requesters).select(problems);
    }

    /**
     * What a Jar-in-Jar entry is when it isn't a library, else null. {@code ContainedDeps} keeps Forge's behaviour.
     */
    private static @Nullable String refusal(SourceScan scan) {
        Source.Nest nest = scan.source().nest();
        if (nest == null || !nest.jij()) {
            return null;
        }
        if (scan.manifest().containsKey(ManifestKeys.CORE_PLUGIN)) {
            return "a coremod";
        }
        if (scan.manifest().containsKey(ManifestKeys.TWEAK_CLASS)) {
            return "a tweaker";
        }
        ModDescriptor mod = scan.facet(Facets.MOD);
        if (mod != null) {
            return mod.kind() == ModDescriptor.Kind.MOD ? "a mod" : null;
        }
        List<Facets.ModInfo> forge = scan.facet(Facets.FORGE_MOD);
        return forge != null && !forge.isEmpty() || scan.has("mcmod.info") ? "a Forge mod" : null;
    }

    private static boolean accepted(List<Range> ranges, String version, boolean sidecarsOnly) {
        DefaultArtifactVersion parsed = new DefaultArtifactVersion(version);
        for (Range range : ranges) {
            if ((!sidecarsOnly || range.sidecar()) && !range.range().containsVersion(parsed)) {
                return false;
            }
        }
        return true;
    }

    private List<SourceScan> select(List<String> problems) {
        ObjSet<Source> refused = ObjSet.create();
        for (SourceScan scan : scans) {
            // The classpath is the launcher's to decide
            if (scan.source().origin() != Origin.GAME && !scan.loadsOn(client)) {
                CleanroomLog.bedrock()
                        .info("Dropping {}, because it loads only on the {}", scan.source(),
                                client ? "server" : "client");
                refused.add(scan.source());
            }
        }
        for (SourceScan scan : scans) {
            String kind = refusal(scan);
            if (kind != null && !refused.contains(scan.source())) {
                problems.add(requesters.label(Objects.requireNonNull(scan.source().parent())) + " nests "
                                + scan.source().path().getFileName() + ", which is " + kind
                                + ". Jar-in-Jar carries libraries only, so install it on its own");
                refused.add(scan.source());
            }
        }
        ObjSet<Path> reported = ObjSet.create();
        for (SourceScan scan : scans) {
            List<String> found = scan.facet(Facets.MOD_PROBLEMS);
            if (found != null && !refused.contains(scan.source()) && reported.add(scan.source().path())) {
                problems.addAll(found);
            }
        }
        ObjSet<Source> kept = ObjSet.create();
        scans.stream().map(SourceScan::source).filter(source -> !refused.contains(source)).forEach(kept::add);
        for (int round = 0;; round++) {
            List<SourceScan> candidates = candidates(refused, kept);
            ObjSet<Source> next = ObjSet.create();
            ObjSet<Source> lost = lost(candidates, null);
            candidates.stream().map(SourceScan::source).filter(source -> !lost.contains(source)).forEach(next::add);
            if (next.equals(kept)) {
                break;
            }
            if (round == scans.size()) {
                problems.add("Bedrock could not settle which nested jars load. Remove the mods that nest different "
                                + "versions of one library and try again");
                break;
            }
            kept = next;
        }
        ObjSet<Source> lost = lost(candidates(refused, kept), problems);
        List<SourceScan> out = new ArrayList<>(scans.size());
        ObjSet<Path> loaded = ObjSet.create();
        for (SourceScan scan : scans) {
            Source source = scan.source();
            if (kept.contains(source) && !lost.contains(source)) {
                // A jar several surviving parents nest loads once
                if (loaded.add(source.path())) {
                    out.add(scan);
                }
            } else if (!refused.contains(source) && !lost.contains(source)) {
                CleanroomLog.bedrock().info("Dropping {}, because {} was dropped", source, source.parent());
            }
        }
        return out;
    }

    private List<SourceScan> candidates(ObjSet<Source> refused, ObjSet<Source> kept) {
        List<SourceScan> out = new ArrayList<>();
        for (SourceScan scan : scans) {
            if (refused.contains(scan.source())) {
                continue;
            }
            Source parent = scan.source().parent();
            while (parent != null && kept.contains(parent)) {
                parent = parent.parent();
            }
            if (parent == null) {
                out.add(scan);
            }
        }
        return out;
    }

    /**
     * One round over the candidates.
     *
     * @param problems null for a silent round, else the round logs what it drops and reports what no version fits
     */
    private ObjSet<Source> lost(List<SourceScan> candidates, @Nullable List<String> problems) {
        // A copy beaten on its mod id must not also beat its Maven-Artifact siblings, so settle those losers first
        ObjSet<Source> beaten = ObjSet.create();
        int before;
        do {
            before = beaten.size();
            lost(candidates, beaten, null);
        } while (beaten.size() != before);
        return lost(candidates, beaten, problems);
    }

    /**
     * @param beaten sources that lost on their mod id in an earlier pass, which gains this pass's
     */
    private ObjSet<Source> lost(List<SourceScan> candidates, ObjSet<Source> beaten, @Nullable List<String> problems) {
        Obj2ObjMultimap<String, Range> wanted = Obj2ObjMultimap.list();
        for (SourceScan scan : candidates) {
            for (Map.Entry<String, Dependency> relation : relations(scan)) {
                Dependency dependency = relation.getValue();
                Range range = Range.of(dependency.range(), List.of(relation.getKey()), false, problems != null);
                if (range != null) {
                    wanted.put(dependency.id(), range);
                }
            }
        }
        ObjSet<Source> lost = ObjSet.create();
        Obj2ObjMap<String, List<SourceScan>> byKey = Obj2ObjMap.linked();
        for (SourceScan scan : candidates) {
            MavenArtifact artifact = artifact(scan);
            if (artifact != null) {
                byKey.computeIfAbsent(artifact.key(), _ -> new ArrayList<>()).add(scan);
            }
        }
        byKey.forEach((key, holders) -> {
            List<Range> ranges = new ArrayList<>();
            wanted.get(key).forEach(ranges::add);
            holders.forEach(holder -> sidecarRange(holder, ranges, problems));
            Function<SourceScan, String> version = scan -> Objects.requireNonNull(artifact(scan)).version();
            String name = Objects.requireNonNull(artifact(holders.getFirst())).name();
            List<SourceScan> standing = holders.stream().filter(holder -> !beaten.contains(holder.source())).toList();
            if (!standing.isEmpty()) {
                choose(name, standing, version, ranges, lost, problems);
            }
        });
        Obj2ObjSortedMap<String, Obj2ObjMap<SourceScan, String>> mods = Obj2ObjMap.tree();
        for (SourceScan scan : candidates) {
            if (!lost.contains(scan.source())) {
                scan.mods()
                        .forEach(mod -> mods.computeIfAbsent(mod.id(), _ -> Obj2ObjMap.linked())
                                .putIfAbsent(scan, Objects.requireNonNullElse(mod.version(), "")));
            }
        }
        mods.forEach((id, holders) -> {
            if (holders.keyStream().filter(scan -> scan.source().origin() != Origin.NESTED).count() > 1) {
                if (problems != null) {
                    StringBuilder problem = new StringBuilder("Mod '" + id
                                    + "' is in more than one jar. Remove all but one of them:");
                    holders.forEach((scan, version) -> {
                        problem.append("\n  ")
                                .append(scan.source())
                                .append(version.isEmpty() ? "" : ", version " + version);
                        if (scan.source().parent() != null) {
                            problem.append(", nested in ").append(scan.source().parent());
                        }
                    });
                    problems.add(problem.toString());
                }
                return;
            }
            List<Range> ranges = new ArrayList<>();
            wanted.get(id).forEach(ranges::add);
            holders.keyStream()
                    .filter(holder -> artifact(holder) == null)
                    .forEach(holder -> sidecarRange(holder, ranges, problems));
            choose(id, holders.keyStream().toList(), holders::get, ranges, beaten, problems);
        });
        lost.addAll(beaten);
        return lost;
    }

    /**
     * Keeps the newest holder every range accepts, else the newest every sidecar accepts. A {@code requires} the
     * winner misses is {@link DeclaredMods}'s to report.
     */
    private void choose(String name, List<SourceScan> holders, Function<SourceScan, String> version, List<Range> ranges,
            ObjSet<Source> lost, @Nullable List<String> problems) {
        SourceScan kept = holders.stream()
                .filter(scan -> scan.source().origin() == Origin.GAME)
                .findFirst()
                .orElse(null);
        String why = "the game ships it";
        if (kept == null) {
            List<SourceScan> pool = holders.stream()
                    .filter(scan -> accepted(ranges, version.apply(scan), false))
                    .toList();
            why = "it is newer";
            if (pool.isEmpty()) {
                pool = holders.stream().filter(scan -> accepted(ranges, version.apply(scan), true)).toList();
            }
            if (pool.isEmpty()) {
                pool = holders;
                if (problems != null) {
                    problems.add(noFit(name, holders, version, ranges));
                }
            } else if (pool.size() < holders.size()) {
                why = "it is the newest that every range accepts";
            }
            for (SourceScan scan : pool) {
                int order = kept == null
                        ? 1
                        : new ComparableVersion(version.apply(scan)).compareTo(new ComparableVersion(
                                version.apply(kept)));
                if (order > 0 || order == 0 && rank(scan) > rank(kept)) {
                    kept = scan;
                }
            }
        }
        for (SourceScan scan : holders) {
            if (scan != kept) {
                lost.add(scan.source());
                if (problems != null && !scan.source().path().equals(kept.source().path())) {
                    CleanroomLog.bedrock()
                            .info("Dropping {} {}{}, because {} {}{} is kept, as {}", name, version.apply(scan),
                                    by(scan), name, version.apply(kept), by(kept), why);
                }
            }
        }
    }

    /**
     * Breaks a tie between equal versions. A top-level source beats a nested one, unless it only copies a nested jar,
     * which keeps the nested jar's requesters.
     */
    private int rank(SourceScan scan) {
        return copies.containsKey(scan.source()) ? 0 : scan.source().origin() == Origin.NESTED ? 1 : 2;
    }

    private String noFit(String name, List<SourceScan> holders, Function<SourceScan, String> version,
            List<Range> ranges) {
        StringBuilder problem = new StringBuilder("No version of " + name + " fits what the mods nesting it ask for:");
        for (Range range : ranges) {
            if (range.sidecar()) {
                problem.append("\n  ")
                        .append(range.spec())
                        .append(" required by ")
                        .append(String.join(", ", range.requesters()));
            }
        }
        problem.append("\nFound:");
        for (SourceScan scan : holders) {
            problem.append("\n  ").append(version.apply(scan)).append(by(scan));
        }
        return problem.toString();
    }

    /**
     * @param problems null for a silent round, else joined by a range that doesn't parse, which a sidecar can't leave out
     */
    private void sidecarRange(SourceScan holder, List<Range> ranges, @Nullable List<String> problems) {
        Source.Nest nest = holder.source().nest();
        if (nest != null && nest.range() != null) {
            Range range = Range.of(nest.range(), requesters.of(holder), true, false);
            if (range != null) {
                ranges.add(range);
            } else if (problems != null) {
                problems.add(requesters.label(Objects.requireNonNull(holder.source().parent())) + " nests "
                                + holder.source().path().getFileName() + " with the Version-Range '" + nest.range()
                                + "', which is no range. Its sidecar needs one such as '[1.2,)' or '[1.0,2.0)'");
            }
        }
    }

    /**
     * {@code requires} and {@code optional} with a range, by the id of the mod that declares them. A Forge mod's come
     * from its dependency string.
     */
    private List<Map.Entry<String, Dependency>> relations(SourceScan scan) {
        List<Map.Entry<String, Dependency>> out = new ArrayList<>();
        ModDescriptor own = scan.facet(Facets.MOD);
        if (own != null) {
            own.relations().dependencies().forEach(dependency -> out.add(Map.entry(own.id(), dependency)));
        } else {
            List<Facets.ModInfo> infos = scan.facet(Facets.FORGE_MOD);
            for (Facets.ModInfo info : infos == null ? List.<Facets.ModInfo>of() : infos) {
                if (info.rules() != null) {
                    List<Dependency> parsed = new ArrayList<>();
                    DeclaredMods.rules(info.id(), info.rules(), null, parsed);
                    parsed.forEach(dependency -> out.add(Map.entry(info.id(), dependency)));
                }
            }
        }
        out.removeIf(entry -> entry.getValue().relation() == Relation.CONFLICTS
                || entry.getValue().range().equals("*")
                || entry.getValue().side() != EnabledSide.BOTH
                        && entry.getValue().side() != (client ? EnabledSide.CLIENT : EnabledSide.SERVER));
        return out;
    }

    private @Nullable MavenArtifact artifact(SourceScan scan) {
        MavenArtifact artifact = scan.artifact();
        if (artifact != null) {
            return artifact;
        }
        SourceScan copy = copies.get(scan.source());
        return copy == null ? null : copy.artifact();
    }

    private String by(SourceScan scan) {
        List<String> requesters = this.requesters.of(scan);
        return requesters.isEmpty()
                ? " (" + scan.source() + ")"
                : " (required by " + String.join(", ", requesters) + ")";
    }

    /**
     * @param sidecar whether a nesting parent asked for it. A launch fails when such a range isn't met, while a mod's
     *                relation only affects which version is kept
     */
    private record Range(String spec, VersionRange range, List<String> requesters, boolean sidecar) {

        static @Nullable Range of(String spec, List<String> requesters, boolean sidecar, boolean warn) {
            try {
                return new Range(spec, VersionRange.createFromVersionSpec(spec), requesters, sidecar);
            } catch (InvalidVersionSpecificationException e) {
                if (warn) {
                    CleanroomLog.bedrock().warn("Ignoring the unreadable version range '{}' of {}", spec, requesters);
                }
                return null;
            }
        }

    }

}
