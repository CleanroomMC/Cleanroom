/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.discovery;

import com.cleanroommc.cleanroom.util.HideFromUserdev;

import com.google.common.collect.ForwardingSetMultimap;
import com.google.common.collect.ImmutableSet;
import com.google.common.collect.ImmutableSetMultimap;
import com.google.common.collect.SetMultimap;
import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.discovery.ASMDataTable;
import net.minecraftforge.fml.common.discovery.ModCandidate;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.Stream;

/**
 * The {@link ASMDataTable} mods get. The code index answers for the sources it holds, next to what mods add.
 */
@HideFromUserdev(replacement = "com.cleanroommc.cleanroom.boot.bedrock.SourceIndex")
public final class IndexedDataTable extends ASMDataTable {

    // Sources join in parallel, so reads sort to give mods the same order every launch
    private static final Comparator<ASMData> ORDER = Comparator.comparing(ASMData::getClassName)
            .thenComparing(ASMData::getObjectName, Comparator.nullsFirst(Comparator.naturalOrder()));

    private final Map<String, Set<ASMData>> added = new ConcurrentHashMap<>();
    private final Queue<ModSource> indexed = new ConcurrentLinkedQueue<>();
    /**
     * By type, then by the source's file
     */
    private final Map<String, SetMultimap<File, ASMData>> found = new ConcurrentHashMap<>();
    private final Map<ModContainer, SetMultimap<String, ASMData>> containerData = new ConcurrentHashMap<>();
    private final Queue<ModContainer> containers = new ConcurrentLinkedQueue<>();
    private final Map<String, Set<ModSource>> packages = new ConcurrentHashMap<>();

    /**
     * The sources holding a class directly in the package.
     */
    public static Set<ModSource> sources(ASMDataTable table, String pkg) {
        return table instanceof IndexedDataTable indexed
                ? indexed.sources(pkg)
                : table.getCandidatesFor(pkg).stream().map(ModCandidate::source).collect(ImmutableSet.toImmutableSet());
    }

    /**
     * @return null for a container the table doesn't know
     */
    @Override
    public @Nullable SetMultimap<String, ASMData> getAnnotationsFor(ModContainer container) {
        SetMultimap<String, ASMData> annotations = containerData.get(container);
        if (annotations == null && containers.contains(container)) {
            annotations = containerData.computeIfAbsent(container, key -> new SourceData(key.getSource()));
        }
        return annotations;
    }

    @Override
    public Set<ASMData> getAll(String type) {
        return ImmutableSet.copyOf(find(type).values());
    }

    @Override
    public void addASMData(ModCandidate candidate, String annotation, String className, @Nullable String objectName,
            @Nullable Map<String, Object> annotationInfo) {
        added.computeIfAbsent(annotation, key -> ConcurrentHashMap.newKeySet())
                .add(new ASMData(candidate, annotation, className, objectName, annotationInfo));
        found.remove(annotation);
    }

    @Override
    public void addContainer(ModContainer container) {
        containers.add(container);
    }

    @Override
    public void registerPackage(ModCandidate candidate, String pkg) {
        packages.computeIfAbsent(pkg, key -> ConcurrentHashMap.newKeySet()).add(candidate.source());
    }

    @Override
    public Set<ModCandidate> getCandidatesFor(String pkg) {
        return sources(pkg).stream().map(ModSource::candidate).collect(ImmutableSet.toImmutableSet());
    }

    /**
     * Answers for the source's classes from the code index.
     */
    void index(ModSource source) {
        indexed.add(source);
        found.clear();
    }

    private Set<ModSource> sources(String pkg) {
        return Stream.concat(packages.getOrDefault(pkg, Set.of()).stream(),
                indexed.stream().filter(source -> source.holds(pkg)))
                .sorted(Comparator.comparing(ModSource::file))
                .collect(ImmutableSet.toImmutableSet());
    }

    private SetMultimap<File, ASMData> find(String type) {
        return found.computeIfAbsent(type, key -> {
            Map<File, List<ASMData>> files = new TreeMap<>();
            for (ASMData data : added.getOrDefault(key, Set.of())) {
                files.computeIfAbsent(data.getCandidate().getModContainer(), file -> new ArrayList<>()).add(data);
            }
            for (ModSource source : indexed) {
                ForgeAnnotations.find(source, key, data -> files.computeIfAbsent(source.file(),
                                file -> new ArrayList<>())
                                .add(data));
            }
            ImmutableSetMultimap.Builder<File, ASMData> builder = ImmutableSetMultimap.builder();
            files.forEach((file, datas) -> {
                datas.sort(ORDER);
                builder.putAll(file, datas);
            });
            return builder.build();
        });
    }

    /**
     * One source's part of the table. A key reads only its own type, and anything else collects the whole source.
     */
    private final class SourceData extends ForwardingSetMultimap<String, ASMData> {

        private final File source;

        private @Nullable SetMultimap<String, ASMData> all;

        private SourceData(File source) {
            this.source = source;
        }

        @Override
        public Set<ASMData> get(String type) {
            return find(type).get(source);
        }

        @Override
        public boolean containsKey(@Nullable Object type) {
            return type instanceof String name && !get(name).isEmpty();
        }

        @Override
        protected synchronized SetMultimap<String, ASMData> delegate() {
            if (all == null) {
                List<ASMData> datas = new ArrayList<>();
                added.values().forEach(datas::addAll);
                datas.removeIf(data -> !data.getCandidate().getModContainer().equals(source));
                indexed.stream()
                        .filter(indexed -> indexed.file().equals(source))
                        .forEach(indexed -> ForgeAnnotations.all(indexed, datas::add));
                datas.sort(ORDER);
                ImmutableSetMultimap.Builder<String, ASMData> builder = ImmutableSetMultimap.builder();
                datas.forEach(data -> builder.put(data.getAnnotationName(), data));
                all = builder.build();
            }
            return all;
        }

    }

}
