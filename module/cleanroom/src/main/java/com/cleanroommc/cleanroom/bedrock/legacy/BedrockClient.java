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

import com.cleanroommc.cleanroom.boot.args.LaunchContext;
import com.cleanroommc.cleanroom.util.Blackboard;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjOrderedMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import net.minecraft.launchwrapper.ITweaker;
import net.minecraft.launchwrapper.LaunchClassLoader;
import net.minecraftforge.fml.common.launcher.Yggdrasil;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class BedrockClient implements ITweaker {

    private final Obj2ObjOrderedMap<String, String> launchArgs = Obj2ObjMap.linked();
    private final List<String> standaloneArgs = new ArrayList<>();
    /**
     * Keys that hold no value, Forge's readers interpret these as "" (blank strings)
     */
    private final ObjSet<String> flags = ObjSet.create();

    public BedrockClient() {
        System.getProperties().putIfAbsent("java.net.preferIPv4Stack", "true");
    }

    @Override
    public void acceptOptions(List<String> args, File gameDir, File assetsDir, String profile) {
        Blackboard.<Map<String, String>>legacy("launchArgs", Map.class).set(launchArgs.asMap());
        String key = null;
        for (String arg : args) {
            if (!arg.startsWith("-")) {
                if (key != null) {
                    launchArgs.put(key, arg);
                    flags.remove(key);
                    key = null;
                } else {
                    standaloneArgs.add(arg);
                }
                continue;
            }
            if (key != null) {
                launchArgs.put(key, "");
                flags.add(key);
            }
            int equals = arg.indexOf('=');
            if (equals >= 0) {
                launchArgs.put(arg.substring(0, equals), arg.substring(equals + 1));
                flags.remove(arg.substring(0, equals));
                key = null;
            } else {
                key = arg;
            }
        }
        if (key != null) {
            launchArgs.put(key, "");
            flags.add(key);
        }
        launchArgs.putIfAbsent("--version", profile != null ? profile : "UnknownFMLProfile");
        if (gameDir != null) {
            launchArgs.putIfAbsent("--gameDir", gameDir.getAbsolutePath());
        }
        if (assetsDir != null) {
            launchArgs.putIfAbsent("--assetsDir", assetsDir.getAbsolutePath());
        }
        Yggdrasil.login(launchArgs.asMap());
        Blackboard.<Map<String, String>>legacy("forgeLaunchArgs", Map.class).set(new HashMap<>(launchArgs.asMap()));
    }

    @Override
    public void injectIntoClassLoader(LaunchClassLoader classLoader) { }

    @Override
    public String getLaunchTarget() {
        return "net.minecraft.client.main.Main";
    }

    /**
     * Without {@code --mods} and {@code --modListFile}, which Bedrock reads and the game doesn't know.
     */
    @Override
    public String[] getLaunchArguments() {
        List<String> out = new ArrayList<>(standaloneArgs);
        launchArgs.forEach((key, value) -> {
            if (!key.equals("--" + LaunchContext.MODS) && !key.equals("--" + LaunchContext.MOD_LIST_FILE)) {
                out.add(key);
                if (!flags.contains(key)) {
                    out.add(value);
                }
            }
        });
        return out.toArray(String[]::new);
    }

}
