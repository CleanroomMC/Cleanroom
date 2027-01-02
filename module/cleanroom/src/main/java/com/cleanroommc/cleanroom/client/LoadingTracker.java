/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client;

import com.cleanroommc.cleanroom.boot.util.LaunchProgress;
import com.cleanroommc.cleanroom.client.sdl.SDL;
import com.cleanroommc.cleanroom.client.sdl.Window;
import com.cleanroommc.cleanroom.config.ClientConfig;
import com.cleanroommc.cleanroom.strata.client.AsyncModelLoad;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import net.minecraftforge.fml.common.ProgressManager;
import net.minecraftforge.fml.common.ProgressManager.ProgressBar;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

public final class LoadingTracker {

    private static final int MAX_PROGRESS = 10000;
    private static final long TASKBAR_UPDATE_DEBOUNCE_NANOS = 100_000_000L;

    private LoadingTracker() { }

    public static final class Phase {

        private static final List<Phase> REGISTRY = new ArrayList<>();

        private final String name;
        private final String displayName;
        private final int defaultWeight;

        private int index;

        private Phase(String name, String displayName, int defaultWeight) {
            this.name = name;
            this.displayName = displayName;
            this.defaultWeight = defaultWeight;
        }

        public String getName() {
            return name;
        }

        public String getDisplayName() {
            return displayName;
        }

        public int getDefaultWeight() {
            return defaultWeight;
        }

        public int getIndex() {
            return index;
        }

        public static final Phase CONSTRUCTING = register("CONSTRUCTING", "Constructing Mods", 700);
        public static final Phase LOADING_RESOURCES = register("LOADING_RESOURCES", "Loading Resources", 250);
        public static final Phase RELOADING = register("RELOADING", "Reloading", 250);
        public static final Phase PREINIT = register("PREINIT", "Pre-initializing Mods", 900);
        public static final Phase LOADING_SOUNDS = register("LOADING_SOUNDS", "Loading sounds", 150);
        public static final Phase RENDERING_SETUP = register("RENDERING_SETUP", "Rendering Setup", 150);
        public static final Phase RELOAD_BLOCKS = register("RELOAD_BLOCKS", "ModelLoader: blocks", 1200);
        public static final Phase RELOAD_ITEMS = register("RELOAD_ITEMS", "ModelLoader: items", 1300);
        public static final Phase RELOAD_TEXTURES = register("RELOAD_TEXTURES", "Texture stitching", 400);
        public static final Phase TEXTURE_CREATION = register("TEXTURE_CREATION", "Texture creation", 700);
        public static final Phase TEXTURE_MIPMAP_UPLOAD = register("TEXTURE_MIPMAP_UPLOAD", "Texture mipmap and upload",
                900);
        public static final Phase RELOAD_BAKING = register("RELOAD_BAKING", "ModelLoader: baking", 1600);
        public static final Phase INIT = register("INIT", "Initializing Mods", 800);
        public static final Phase POSTINIT = register("POSTINIT", "Post-initializing Mods", 600);
        public static final Phase AVAILABLE = register("AVAILABLE", "Completing Load", 200);
        public static final Phase MOD_ID_MAPPING = register("MOD_ID_MAPPING", "ModIdMapping", 150);
        public static final Phase FINISHING = register("FINISHING", "Finishing", 100);

        private static Phase register(String name, String displayName, int defaultWeight) {
            Phase phase = new Phase(name, displayName, defaultWeight);
            phase.index = REGISTRY.size();
            REGISTRY.add(phase);
            return phase;
        }

        static List<Phase> getAll() {
            return Collections.unmodifiableList(REGISTRY);
        }

        static int count() {
            return REGISTRY.size();
        }

    }

    private static final int TIMING_FILE_VERSION = 4;

    private static int[] phaseFrom;
    private static int[] phaseTo;
    private static long[] phaseStartNano;
    private static long[] phaseDurationMs;

    private static Phase currentPhase = null;
    private static int lastProgress = 0;
    private static long lastTaskbarUpdateNanos = 0L;
    private static boolean initialized = false;

    private static final String TIMING_FILE_NAME = "cleanroom_load_timings.dat";

    private static final Map<String, Phase> TITLE_TO_PHASE = new HashMap<>();
    // Bars Strata's first model and sprite load pushed from its own thread
    private static final ObjSet<ProgressBar> LOADER_BARS = ObjSet.concurrent();

    static {
        TITLE_TO_PHASE.put("Construction", Phase.CONSTRUCTING);
        TITLE_TO_PHASE.put("Loading Resources", Phase.LOADING_RESOURCES);
        TITLE_TO_PHASE.put("Reloading", Phase.RELOADING);
        TITLE_TO_PHASE.put("PreInitialization", Phase.PREINIT);
        TITLE_TO_PHASE.put("Loading sounds", Phase.LOADING_SOUNDS);
        TITLE_TO_PHASE.put("Rendering Setup", Phase.RENDERING_SETUP);
        TITLE_TO_PHASE.put("ModelLoader: blocks", Phase.RELOAD_BLOCKS);
        TITLE_TO_PHASE.put("ModelLoader: items", Phase.RELOAD_ITEMS);
        TITLE_TO_PHASE.put("Texture stitching", Phase.RELOAD_TEXTURES);
        TITLE_TO_PHASE.put("Texture creation", Phase.TEXTURE_CREATION);
        TITLE_TO_PHASE.put("Texture mipmap and upload", Phase.TEXTURE_MIPMAP_UPLOAD);
        TITLE_TO_PHASE.put("ModelLoader: baking", Phase.RELOAD_BAKING);
        TITLE_TO_PHASE.put("Initialization", Phase.INIT);
        TITLE_TO_PHASE.put("PostInitialization", Phase.POSTINIT);
        TITLE_TO_PHASE.put("LoadComplete", Phase.AVAILABLE);
        TITLE_TO_PHASE.put("ModIdMapping", Phase.MOD_ID_MAPPING);
    }

    public static void init() {
        int phaseCount = Phase.count();
        phaseStartNano = new long[phaseCount];
        phaseDurationMs = new long[phaseCount];
        currentPhase = null;
        lastProgress = 0;
        lastTaskbarUpdateNanos = 0L;

        int[] weights = loadHistory();
        if (weights == null) {
            weights = new int[phaseCount];
            for (int i = 0; i < phaseCount; i++) {
                weights[i] = Phase.getAll().get(i).getDefaultWeight();
            }
        }

        phaseFrom = new int[phaseCount];
        phaseTo = new int[phaseCount];
        long totalWeight = 0;
        for (int w : weights) {
            totalWeight += w;
        }
        if (totalWeight <= 0) {
            totalWeight = 1;
        }

        int cursor = 0;
        for (int i = 0; i < phaseCount; i++) {
            phaseFrom[i] = cursor;
            int span = (int) (weights[i] * (long) MAX_PROGRESS / totalWeight);
            if (span < 1) {
                span = 1;
            }
            cursor += span;
            phaseTo[i] = cursor;
        }

        phaseTo[phaseCount - 1] = MAX_PROGRESS;

        initialized = true;

        ProgressManager.setListener(new ProgressManager.Listener() {

            @Override
            public void onPush(ProgressBar bar) {
                LoadingTracker.onBarPush(bar);
                publishSplash();
            }

            @Override
            public void onStep(ProgressBar bar) {
                LoadingTracker.onBarStep(bar);
                publishSplash();
            }

            @Override
            public void onPop(ProgressBar bar) {
                LoadingTracker.onBarPop(bar);
                publishSplash();
            }

        });

        if (ClientConfig.windowsStyles.updateWindowsTaskbarProgress) {
            setWindowProgress(Window.Progress.NORMAL, 0.0F);
        } else {
            setWindowProgress(Window.Progress.INDETERMINATE, 0.0F);
        }
    }

    public static void finish() {
        if (!initialized) {
            return;
        }

        if (currentPhase != null) {
            endPhaseTimer(currentPhase);
        }

        setWindowProgress(Window.Progress.NORMAL, 1.0F);
        saveHistory();

        initialized = false;
        currentPhase = null;
        ProgressManager.setListener(null);
    }

    public static void beginPhase(Phase phase) {
        if (!initialized) {
            return;
        }

        if (currentPhase != null) {
            if (phase.getIndex() <= currentPhase.getIndex()) {
                return;
            }
            endPhaseTimer(currentPhase);
        }

        currentPhase = phase;
        phaseStartNano[phase.getIndex()] = System.nanoTime();

        updateProgress(phase, 0.0);
    }

    static void onBarPush(ProgressBar bar) {
        if (AsyncModelLoad.onLoader()) {
            LOADER_BARS.add(bar);
        }
        if (!initialized || AsyncModelLoad.onLoader()) {
            return;
        }
        Object tag = bar.getPhaseTag();
        if (tag instanceof Phase) {
            beginPhase((Phase) tag);
            return;
        }
        Phase phase = TITLE_TO_PHASE.get(bar.getTitle());
        if (phase != null && currentPhase != null && phase.getIndex() > currentPhase.getIndex()) {
            beginPhase(phase);
        }
    }

    static void onBarStep(ProgressBar bar) {
        if (!initialized || currentPhase == null || AsyncModelLoad.onLoader()) {
            return;
        }
        Phase phase = resolvePhase(bar);
        if (phase == currentPhase) {
            updateProgress(currentPhase, getSubProgress(bar));
        }
    }

    static void onBarPop(ProgressBar bar) {
        LOADER_BARS.remove(bar);
        if (!initialized || currentPhase == null || AsyncModelLoad.onLoader()) {
            return;
        }
        Phase phase = resolvePhase(bar);
        if (phase == currentPhase) {
            updateProgress(currentPhase, 1.0);
        }
    }

    /**
     * Shows the phase, the innermost bar of each thread and the whole load's progress on the splash.
     */
    private static void publishSplash() {
        ProgressBar client = null;
        ProgressBar loader = null;
        for (Iterator<ProgressBar> bars = ProgressManager.barIterator(); bars.hasNext();) {
            ProgressBar bar = bars.next();
            if (LOADER_BARS.contains(bar)) {
                loader = bar;
            } else {
                client = bar;
            }
        }
        Phase phase = currentPhase;
        LaunchProgress.loading(phase == null ? null : phase.getDisplayName(), describe(client), describe(loader),
                lastProgress / (float) MAX_PROGRESS, ClientConfig.windowsStyles.updateWindowsTaskbarProgress);
    }

    private static String describe(ProgressBar bar) {
        if (bar == null) {
            return "";
        }
        String text = bar.getMessage().isEmpty() ? bar.getTitle() : bar.getTitle() + ": " + bar.getMessage();
        return bar.getSteps() > 1 ? text + " (" + bar.getStep() + "/" + bar.getSteps() + ")" : text;
    }

    private static Phase resolvePhase(ProgressBar bar) {
        Object tag = bar.getPhaseTag();
        if (tag instanceof Phase) {
            return (Phase) tag;
        }
        return TITLE_TO_PHASE.get(bar.getTitle());
    }

    public static Phase phaseForEventDescription(String description) {
        return TITLE_TO_PHASE.get(description);
    }

    private static double getSubProgress(ProgressBar bar) {
        return bar.getSteps() > 0 ? (double) bar.getStep() / bar.getSteps() : 0.0;
    }

    private static void updateProgress(Phase phase, double subProgress) {
        int idx = phase.getIndex();
        int from = phaseFrom[idx];
        int to = phaseTo[idx];
        int progress = from + (int) ((to - from) * Math.clamp(subProgress, 0.0, 1.0));

        if (progress > lastProgress) {
            lastProgress = progress;
            if (ClientConfig.windowsStyles.updateWindowsTaskbarProgress) {
                long now = System.nanoTime();
                if (lastTaskbarUpdateNanos == 0L || now - lastTaskbarUpdateNanos >= TASKBAR_UPDATE_DEBOUNCE_NANOS) {
                    lastTaskbarUpdateNanos = now;
                    setWindowProgress(Window.Progress.NORMAL, progress / (float) MAX_PROGRESS);
                }
            }
        }
    }

    private static void endPhaseTimer(Phase phase) {
        int idx = phase.getIndex();
        if (phaseStartNano[idx] > 0) {
            phaseDurationMs[idx] = (System.nanoTime() - phaseStartNano[idx]) / 1_000_000L;
        }
    }

    private static void setWindowProgress(Window.Progress state, float value) {
        Window window = SDL.window();
        if (window == null) {
            return;
        }
        try {
            window.progress(state, value);
        } catch (Throwable t) {
            CleanroomLog.splash().debug("LoadingTracker: Failed to set window progress", t);
        }
    }

    private static File getTimingFile() {
        return CleanroomEnvironment.configDirectory().resolve(TIMING_FILE_NAME).toFile();
    }

    private static int[] loadHistory() {
        File file = getTimingFile();
        if (!file.isFile()) {
            return null;
        }

        try (DataInputStream dis = new DataInputStream(new FileInputStream(file))) {
            int version = dis.readInt();
            if (version != TIMING_FILE_VERSION) {
                return null;
            }

            int count = dis.readInt();
            Obj2IntMap<String> saved = Obj2IntMap.create(count);
            for (int i = 0; i < count; i++) {
                String name = dis.readUTF();
                int weight = dis.readInt();
                if (weight <= 0) {
                    weight = 1;
                }
                saved.put(name, weight);
            }

            List<Phase> phases = Phase.getAll();
            int[] weights = new int[phases.size()];
            for (int i = 0; i < phases.size(); i++) {
                Phase p = phases.get(i);
                int w = saved.get(p.getName());
                weights[i] = w > 0 ? w : p.getDefaultWeight();
            }
            return weights;
        } catch (IOException e) {
            CleanroomLog.splash().debug("LoadingTracker: Failed to load timing history", e);
            return null;
        }
    }

    private static void saveHistory() {
        boolean hasData = false;
        for (long d : phaseDurationMs) {
            if (d > 0) {
                hasData = true;
                break;
            }
        }
        if (!hasData) {
            return;
        }

        File file = getTimingFile();
        try {
            file.getParentFile().mkdirs();
        } catch (Throwable ignored) { }

        List<Phase> phases = Phase.getAll();
        try (DataOutputStream dos = new DataOutputStream(new FileOutputStream(file))) {
            dos.writeInt(TIMING_FILE_VERSION);
            dos.writeInt(phases.size());
            for (int i = 0; i < phases.size(); i++) {
                dos.writeUTF(phases.get(i).getName());
                dos.writeInt(Math.max(1, (int) phaseDurationMs[i]));
            }
        } catch (IOException e) {
            CleanroomLog.splash().debug("LoadingTracker: Failed to save timing history", e);
        }
    }

}
