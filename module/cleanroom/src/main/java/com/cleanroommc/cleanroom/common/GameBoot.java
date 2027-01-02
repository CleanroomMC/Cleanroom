/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common;

import com.cleanroommc.cleanroom.bedrock.legacy.LegacyLaunch;
import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.Primers;
import com.cleanroommc.cleanroom.boot.args.LaunchContext;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor.PrimerOrder.Stage;
import com.cleanroommc.cleanroom.boot.util.LaunchProgress;
import com.cleanroommc.cleanroom.strata.event.EventRules;
import com.cleanroommc.cleanroom.util.CleanroomEnvironment;

import java.util.Map;

/**
 * The game-loader half of {@code Boot}, loading launch-time rules and running primers and the legacy pass.
 */
public final class GameBoot {

    private GameBoot() { }

    /**
     * @return the game's main class and its arguments
     */
    public static Map.Entry<String, String[]> boot(LaunchContext launch, GameLoader game, Primers primers) {
        EventRules.load(CleanroomEnvironment.gameDirectory());
        primers.start(Stage.EARLY);
        Map.Entry<String, String[]> target = LegacyLaunch.launch(launch, game, primers);
        primers.start(Stage.LATE);
        game.closeRegistration();
        game.pass(0);
        LaunchProgress.stage(LaunchProgress.Stage.MINECRAFT);
        return target;
    }

}
