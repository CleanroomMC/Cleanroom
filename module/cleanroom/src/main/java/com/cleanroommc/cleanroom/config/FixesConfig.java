/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.config;

import net.minecraftforge.common.config.Config;

@Config(modid = "cleanroom", name = "cleanroom/fixes", category = "")
public final class FixesConfig {

    @Config.Comment("Fixes for problems in mods") public static final Mods MODS = new Mods();
    @Config.Comment("Fixes for problems in Minecraft") public static final Vanilla VANILLA = new Vanilla();
    @Config.Comment("Fixes for problems in Forge") public static final Forge FORGE = new Forge();

    private FixesConfig() { }

    public static final class Mods {

        private Mods() { }

    }

    public static final class Vanilla {

        @Config.Comment({
                        "Keep going when a mod reads or sets a property that a block doesn't have, such as when its block turned into air.",
                        "The mod gets a stand-in value or the same state, and the log gets a warning. Turn this off to crash as vanilla does."
                })
        public boolean missingBlockProperties = true;

        private Vanilla() { }

    }

    public static final class Forge {

        private Forge() { }

    }

}
