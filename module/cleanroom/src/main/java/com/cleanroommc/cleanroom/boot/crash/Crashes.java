/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.crash;

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformHistory;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformHistory.AppliedStep;
import com.cleanroommc.cleanroom.boot.transform.internal.TransformHistory.ClassRecord;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.RelativelyOrdered;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import net.minecraft.launchwrapper.Launch;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.jar.JarFile;

/**
 * {@link #digest} combines the findings of registered {@link CrashDigestService} providers into a
 * {@link CrashDigest}. To recognize a failure, register a provider as a service and keep it in a
 * separate package that links only to boot libraries.
 */
public final class Crashes {

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH.mm.ss");

    private static volatile List<CrashDigestService> digesters = RelativelyOrdered.sort(
            List.of(BuiltinDigester.values()), "CrashDigestServices");

    private Crashes() { }

    /**
     * Puts the digesters the loader's sources name beside Cleanroom's own.
     */
    public static void load(ClassLoader loader) {
        List<CrashDigestService> all = new ArrayList<>(List.of(BuiltinDigester.values()));
        Iterator<CrashDigestService> found = ServiceLoader.load(CrashDigestService.class, loader).iterator();
        while (true) {
            try {
                if (!found.hasNext()) {
                    break;
                }
                CrashDigestService digester = found.next();
                all.add(digester);
                CleanroomLog.main()
                        .info("Crash digest service '{}' from {}", digester.id(),
                                digester.getClass().getProtectionDomain().getCodeSource().getLocation());
            } catch (ServiceConfigurationError | LinkageError e) {
                CleanroomLog.main().error("Skipping a crash digest service that failed to load", e);
            }
        }
        digesters = RelativelyOrdered.sort(all, "CrashDigestServices");
    }

    /**
     * What every digester makes of the crash. A digester that fails is skipped.
     */
    public static CrashDigest digest(Crash crash) {
        CrashDigest digest = CrashDigest.NONE;
        for (CrashDigestService digester : digesters) {
            try {
                CrashDigest next = digester.digest(crash);
                if (next != null) {
                    digest = digest.and(next);
                }
            } catch (Throwable e) {
                CleanroomLog.main().warn("The crash digest service '{}' failed", digester.id(), e);
            }
        }
        return digest;
    }

    /**
     * Writes a crash from boot into {@code crash-reports}, as Minecraft writes its own.
     *
     * @param stage what boot was doing
     */
    public static Report boot(Throwable failure, String stage, boolean client) {
        Crash crash = new Crash(failure, "Starting Cleanroom", stage, true, client);
        CrashDigest digest = digest(crash);
        CrashText text = new CrashText(crash, digest, version());
        SourceIndex index = crash.index();
        if (index != null) {
            List<CrashText.Mod> mods = new ArrayList<>();
            for (ModDescriptor mod : index.mods()) {
                SourceScan source = index.mods().source(mod.id());
                mods.add(new CrashText.Mod(mod.id(), mod.version(),
                        source == null ? "" : source.source().path().getFileName().toString(), null));
            }
            text.mods(mods, mods.size());
        }
        String transformed = transformedInStackTrace(failure);
        if (transformed != null) {
            text.note("Transformed classes in the stack trace", transformed);
        }
        String report = text.write();
        Path file = save(report, client);
        CleanroomLog.main().error("{}", report);
        if (file != null) {
            // For launchers and detectors
            System.out.println("#@!@# Game crashed! Crash report saved to: #@!@# " + file);
        }
        return new Report(digest, report, file);
    }

    /**
     * Formats all {@link TransformHistory} records (Mixins, {@code ClassTransformer}s, {@code ByteTransformer}s,
     * and legacy {@code IClassTransformer}s) for classes appearing in {@code failure}'s cause chain.
     *
     * @return null when no class in the stack trace was recorded as transformed
     */
    public static @Nullable String transformedInStackTrace(@Nullable Throwable failure) {
        if (failure == null) {
            return null;
        }
        ObjSet<String> seenClasses = ObjSet.linked();
        for (Throwable cause : Crash.causes(failure)) {
            for (StackTraceElement frame : cause.getStackTrace()) {
                seenClasses.add(frame.getClassName().replace('.', '/'));
            }
        }
        StringBuilder out = new StringBuilder();
        for (String internal : seenClasses) {
            ClassRecord record = TransformHistory.get(internal);
            if (record == null) {
                continue;
            }
            if (!out.isEmpty()) {
                out.append('\n');
            }
            out.append(internal.replace('/', '.')).append(':');
            for (AppliedStep step : record.steps()) {
                out.append("\n\t").append(step.format());
            }
            if (record.failureReplay() != null && record.failureReplay().culprit() != null) {
                out.append("\n\tCULPRIT: ").append(record.failureReplay().culprit().format());
            }
        }
        return out.isEmpty() ? null : out.toString();
    }

    private static @Nullable Path save(String report, boolean client) {
        Path home = Launch.minecraftHome == null ? Path.of("") : Launch.minecraftHome.toPath();
        Path file = home.resolve("crash-reports")
                .resolve("crash-" + LocalDateTime.now().format(FILE_TIME) + (client ? "-client" : "-server") + ".txt")
                .toAbsolutePath();
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, report, StandardCharsets.UTF_8);
            return file;
        } catch (IOException e) {
            CleanroomLog.main().error("Could not save the crash report to {}", file, e);
            return null;
        }
    }

    private static String version() {
        try {
            Path jar = Path.of(Crashes.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            if (Files.isRegularFile(jar)) {
                try (JarFile file = new JarFile(jar.toFile(), false)) {
                    String version = file.getManifest() == null
                            ? null
                            : file.getManifest().getMainAttributes().getValue("Implementation-Version");
                    if (version != null) {
                        return version;
                    }
                }
            }
        } catch (IOException | URISyntaxException _) { }
        return "(development)";
    }

    /**
     * @param file where the report is saved, or null when it couldn't be
     */
    public record Report(CrashDigest digest, String text, @Nullable Path file) { }

}
