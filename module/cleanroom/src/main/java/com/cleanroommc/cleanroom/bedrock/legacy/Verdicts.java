/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.bedrock.legacy;

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.cache.Instance;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.HideFromUserdev;
import com.cleanroommc.vectra.api.collection.objs.ObjCollection;
import com.cleanroommc.vectra.api.multimap.objs.Obj2ObjMultimap;

import org.apache.maven.artifact.versioning.DefaultArtifactVersion;
import org.apache.maven.artifact.versioning.InvalidVersionSpecificationException;
import org.apache.maven.artifact.versioning.VersionRange;
import org.jspecify.annotations.Nullable;

import net.minecraft.launchwrapper.IClassTransformer;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Function;
import java.util.zip.CRC32C;

/**
 * Legacy transformers known to be pure, so the class cache can stand their stored output in for running them. A
 * transformer is pure when its output depends only on its input, the {@code cleanroom}, {@code mods} and
 * {@code classes} instance inputs, and the files its verdict names, and when skipping it leaves no state behind that
 * anything reads.
 * <p>
 * Each line of {@value #TABLE} names a transformer class, the versions of its mod as a Maven range or {@code *}, and
 * what else it reads. That is files relative to the game directory, such as its config, or {@link Instance} inputs
 * as {@code @name}, such as {@code @configs} for one that reads configs it doesn't name.
 */
@HideFromUserdev
final class Verdicts implements Function<IClassTransformer, @Nullable String> {

    static final String TABLE = "META-INF/cleanroom/legacy-verdicts.txt";

    private final SourceIndex index;
    private final Path gameDir;
    private final Obj2ObjMultimap<String, Verdict> verdicts;

    private Verdicts(SourceIndex index, Path gameDir, Obj2ObjMultimap<String, Verdict> verdicts) {
        this.index = index;
        this.gameDir = gameDir;
        this.verdicts = verdicts;
    }

    static Verdicts load(SourceIndex index, Path gameDir) {
        try (InputStream in = Verdicts.class.getClassLoader().getResourceAsStream(TABLE)) {
            if (in == null) {
                throw new IllegalStateException(TABLE + " is missing");
            }
            return new Verdicts(index, gameDir, parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Obj2ObjMultimap<String, Verdict> parse(String table) {
        Obj2ObjMultimap<String, Verdict> verdicts = Obj2ObjMultimap.list();
        for (String line : table.lines().toList()) {
            line = line.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\\s+");
            if (parts.length < 2) {
                throw new IllegalArgumentException("A legacy verdict needs a class and versions: " + line);
            }
            VersionRange range;
            try {
                range = parts[1].equals("*") ? null : VersionRange.createFromVersionSpec(parts[1]);
            } catch (InvalidVersionSpecificationException e) {
                throw new IllegalArgumentException("A legacy verdict names bad versions: " + line, e);
            }
            verdicts.put(parts[0], new Verdict(range, List.of(parts).subList(2, parts.length)));
        }
        return verdicts;
    }

    /**
     * @return the signature of the transformer's verdict, or null when it has none for its mod's version
     */
    @Override
    public @Nullable String apply(IClassTransformer transformer) {
        String name = transformer.getClass().getName();
        ObjCollection<Verdict> candidates = verdicts.get(name);
        if (candidates.isEmpty()) {
            return null;
        }
        String version = version(name);
        for (Verdict verdict : candidates) {
            if (verdict.range == null
                    || version != null && verdict.range.containsVersion(new DefaultArtifactVersion(version))) {
                StringBuilder signature = new StringBuilder("pure ").append(version);
                for (String read : verdict.reads) {
                    String digest = read.startsWith("@") ? Instance.current().digest(read.substring(1)) : crc(read);
                    if (digest == null) {
                        return null;
                    }
                    signature.append(' ').append(read).append('=').append(digest);
                }
                return signature.toString();
            }
        }
        CleanroomLog.bedrock().debug("Transformer {} has no verdict for its version {}", name, version);
        return null;
    }

    /**
     * The version of the first mod in the transformer's source, else its jar's {@code Implementation-Version}.
     */
    private @Nullable String version(String className) {
        SourceScan scan = index.source(className.replace('.', '/'));
        if (scan == null) {
            return null;
        }
        ModDescriptor mod = index.owner(scan);
        return mod == null ? scan.manifest().get("Implementation-Version") : mod.version();
    }

    /**
     * @return null when the file can't be read, so the transformer runs as impure
     */
    private @Nullable String crc(String file) {
        try {
            CRC32C crc = new CRC32C();
            crc.update(Files.readAllBytes(gameDir.resolve(file)));
            return Long.toHexString(crc.getValue());
        } catch (NoSuchFileException e) {
            return "absent";
        } catch (IOException e) {
            CleanroomLog.bedrock().warn("Could not read {}, which a legacy verdict names", file, e);
            return null;
        }
    }

    /**
     * @param range null for any version
     */
    record Verdict(@Nullable VersionRange range, List<String> reads) { }

}
