/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.legacy;

import com.cleanroommc.cleanroom.bedrock.legacy.BedrockClient;

import org.assertj.core.api.InstanceOfAssertFactories;
import org.junit.jupiter.api.Test;

import net.minecraft.launchwrapper.Launch;

import java.io.File;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BedrockClientTest {

    @Test
    void launchArgumentsKeepFlagsValuesAndStrayArguments() {
        BedrockClient client = new BedrockClient();
        client.acceptOptions(List.of("--demo", "--width", "854", "--quickPlay=world", "stray", "--mods", "a.jar",
                        "--fullscreen"),
                new File("game"), null, "1.12.2");

        assertThat(client.getLaunchArguments()).containsExactly("stray", "--demo", "--width", "854", "--quickPlay",
                "world", "--fullscreen", "--version", "1.12.2", "--gameDir", new File("game").getAbsolutePath());
        assertThat(client.getLaunchTarget()).isEqualTo("net.minecraft.client.main.Main");
        assertThat(Launch.blackboard.get("launchArgs"))
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("--demo", "");
    }

}
