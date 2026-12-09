/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot;

import com.cleanroommc.cleanroom.boot.bedrock.NativeLibraries;
import com.cleanroommc.cleanroom.boot.bedrock.Source;
import com.cleanroommc.cleanroom.boot.bedrock.SourceFiles;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import java.io.IOException;
import java.net.URL;
import java.security.SecureClassLoader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

/**
 * The game loader's parent, which defines the classes a class loader exclusion matches, untransformed.
 * Its classes link the JDK, boot libraries, scan services and each other, and no game class.
 * <p>
 * Code a source marks {@link com.cleanroommc.cleanroom.boot.util.Boot} is excluded from the start. A marked package
 * covers every package below it, and a marked class covers its nested classes.
 */
final class SharedLoader extends SecureClassLoader {

    private static final String BOOT = com.cleanroommc.cleanroom.boot.util.Boot.class.descriptorString();
    private static final String PACKAGE_INFO = "/package-info";

    static {
        registerAsParallelCapable();
    }

    private final List<Exclusion> exclusions = new CopyOnWriteArrayList<>();

    private volatile PrefixSet excludedPrefixes = PrefixSet.EMPTY;

    private final PrefixSet bootPackages;
    private final Set<String> bootClasses = new HashSet<>();
    private final ObjSet<Source> defined = ObjSet.concurrent();

    private GameLoader game;

    SharedLoader(ClassLoader parent, SourceIndex index) {
        super("cleanroom-shared", parent);
        Set<String> packages = new HashSet<>();
        for (SourceScan scan : index.sources()) {
            for (String name : scan.code().annotated(BOOT)) {
                if (name.endsWith(PACKAGE_INFO)) {
                    packages.add(name.substring(0, name.length() - PACKAGE_INFO.length() + 1).replace('/', '.'));
                } else {
                    bootClasses.add(name.replace('/', '.'));
                }
            }
        }
        bootPackages = PrefixSet.of(packages);
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        if (late(name) && !excludes(name)) {
            return game.loadClass(name);
        }
        return super.loadClass(name, resolve);
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        String stored = game.stored(name.replace('.', '/'));
        SourceScan scan = game.index().source(stored);
        if (scan == null) {
            throw new ClassNotFoundException(name);
        }
        if (!excludes(name)) {
            if (late(name)) {
                return game.loadClass(name);
            }
            throw new ClassNotFoundException(name
                            + " is a game class, which a class behind a class loader exclusion can't link. Exclusions: "
                            + exclusions);
        }
        // Game loader defined it before the exclusion arrived, and a class never moves
        Class<?> loaded = game.loaded(name);
        if (loaded != null) {
            return loaded;
        }
        byte[] bytes;
        try {
            bytes = game.bytes(scan, stored);
        } catch (IOException e) {
            throw new ClassNotFoundException("Could not read " + name + " from " + scan.source(), e);
        }
        defined.add(scan.source());
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            definePackage(name.substring(0, dot), scan.manifest());
        }
        // LaunchWrapper's parent loader named the jar itself
        // A mod class that makes a File of its location needs that here
        // No transformer adds CompatibilityHooks.toURI to it
        SourceFiles files = game.source(scan);
        return defineClass(name, bytes, 0, bytes.length, files.signed(files.codeSource(), stored + ".class"));
    }

    @Override
    protected String findLibrary(String libname) {
        return NativeLibraries.path(libname);
    }

    /**
     * Answers from the sources this loader defined a class from, so an excluded class reads its own jar's files.
     */
    @Override
    protected URL findResource(String name) {
        return holders(name)
                .findFirst()
                .map(scan -> NativeLibraries.resource(name, game.source(scan).url(name)))
                .orElse(null);
    }

    @Override
    protected Enumeration<URL> findResources(String name) {
        List<URL> urls = new ArrayList<>();
        holders(name).forEach(scan -> urls.add(NativeLibraries.resource(name, game.source(scan).url(name))));
        return Collections.enumeration(urls);
    }

    private Stream<SourceScan> holders(String name) {
        return game.index().precedence().stream().filter(scan -> defined.contains(scan.source()) && scan.has(name));
    }

    void attach(GameLoader game) {
        this.game = game;
    }

    /**
     * @param owner the class that added the exclusion
     * @param late  binary names the game loader was defining when the exclusion arrived, which stay there
     */
    synchronized void exclude(String prefix, String owner, Set<String> late) {
        exclusions.add(new Exclusion(prefix, owner, late));
        excludedPrefixes = PrefixSet.of(prefixes());
    }

    List<String> prefixes() {
        return exclusions.stream().map(Exclusion::prefix).distinct().toList();
    }

    /**
     * @param name a binary name, such as {@code net.minecraft.item.Item}
     */
    boolean excludes(String name) {
        if (excludedPrefixes.test(name)) {
            for (Exclusion exclusion : exclusions) {
                if (name.startsWith(exclusion.prefix) && !exclusion.late.contains(name)) {
                    return true;
                }
            }
        }
        if (bootPackages.test(name)) {
            return true;
        }
        for (String type = name;;) {
            if (bootClasses.contains(type)) {
                return true;
            }
            int nested = type.lastIndexOf('$');
            if (nested < 0) {
                return false;
            }
            type = type.substring(0, nested);
        }
    }

    private boolean late(String name) {
        for (Exclusion exclusion : exclusions) {
            if (exclusion.late.contains(name)) {
                return true;
            }
        }
        return false;
    }

    private void definePackage(String pkg, Obj2ObjMap<String, String> manifest) {
        if (getDefinedPackage(pkg) != null) {
            return;
        }
        try {
            definePackage(pkg, manifest.get("Specification-Title"), manifest.get("Specification-Version"),
                    manifest.get("Specification-Vendor"), manifest.get("Implementation-Title"),
                    manifest.get("Implementation-Version"), manifest.get("Implementation-Vendor"), null);
        } catch (IllegalArgumentException e) {
            // Another thread defined it first
        }
    }

    private record Exclusion(String prefix, String owner, Set<String> late) {

        @Override
        public String toString() {
            return "'" + prefix + "' from " + owner;
        }

    }

}
