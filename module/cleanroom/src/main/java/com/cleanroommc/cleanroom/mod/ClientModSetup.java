/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.mod;

import org.jspecify.annotations.Nullable;

import net.minecraft.client.gui.GuiScreen;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

@SideOnly(Side.CLIENT)
public interface ClientModSetup extends ModSetup {

    /**
     * Sets the screen the mod list's config button opens.
     *
     * @param screen gets the screen to return to
     * @throws IllegalStateException if the mod already set a screen
     */
    ClientModSetup configScreen(Function<GuiScreen, GuiScreen> screen);

    @Override
    <T> ClientModSetup lifecycle(Milestone<T> milestone, Consumer<? super T> listener);

    @Override
    ClientModSetup lifecycle(Milestone<Void> milestone, Runnable listener);

    @Override
    ClientModSetup networkCheck(Function<Peer, @Nullable String> check);

    @Override
    ClientModSetup communicate(Consumer<ModMessage> listener);

    @Override
    ClientModSetup communicate(String mod, String key, Supplier<?> value);

    @Override
    ClientModSetup onClient(Runnable action);

    @Override
    ClientModSetup onServer(Runnable action);

}
