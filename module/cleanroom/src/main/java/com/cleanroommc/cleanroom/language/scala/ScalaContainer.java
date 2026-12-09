/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.language.scala;

import com.cleanroommc.cleanroom.boot.scala.ScalaRuntimes;

import com.google.common.eventbus.EventBus;

import net.minecraftforge.fml.common.DummyModContainer;
import net.minecraftforge.fml.common.LoadController;
import net.minecraftforge.fml.common.ModMetadata;

/**
 * Lists the Scala that Cleanroom provides, which mods written in Scala 3 depend on.
 */
public class ScalaContainer extends DummyModContainer {

    public ScalaContainer() {
        super(new ModMetadata());
        ModMetadata meta = this.getMetadata();
        meta.modId = ScalaRuntimes.MOD_ID;
        meta.name = "Scala Language Provider";
        meta.description = "Scala 2.11 and Scala 3, provided by Cleanroom.";
        meta.version = "3.10.0";
    }

    @Override
    public boolean registerBus(EventBus bus, LoadController controller) {
        return true;
    }

}
