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

import com.cleanroommc.cleanroom.util.HideFromUserdev;

import org.jspecify.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraftforge.fml.client.IModGuiFactory;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import java.util.Set;
import java.util.function.Function;

/**
 * The client half of {@link CleanroomModContainer}, kept apart so a dedicated server never links it.
 */
@SideOnly(Side.CLIENT)
@HideFromUserdev
public final class ClientEntry {

    private ClientEntry() { }

    /**
     * @return null when the mod set no config screen, so Forge falls back to its own
     */
    public static @Nullable IModGuiFactory guiFactory(ModContainer mod) {
        if (!(mod instanceof CleanroomModContainer container) || container.configScreen() == null) {
            return null;
        }
        @SuppressWarnings("unchecked")
        Function<GuiScreen, GuiScreen> screen = (Function<GuiScreen, GuiScreen>) container.configScreen();
        return new IModGuiFactory() {

            @Override
            public void initialize(Minecraft minecraft) { }

            @Override
            public boolean hasConfigGui() {
                return true;
            }

            @Override
            public GuiScreen createConfigGui(GuiScreen parent) {
                return screen.apply(parent);
            }

            @Override
            public Set<RuntimeOptionCategoryElement> runtimeGuiCategories() {
                return Set.of();
            }

        };
    }

    static void setup(CleanroomModContainer container, String className, ClassLoader loader) {
        container.enter(className, ClientMod.class, loader, new Setup(container), ClientMod::setup);
    }

    private static final class Setup extends ModSetupImpl<ClientModSetup> implements ClientModSetup {

        Setup(CleanroomModContainer container) {
            super(container);
        }

        @Override
        public ClientModSetup configScreen(Function<GuiScreen, GuiScreen> screen) {
            open().configScreen(screen);
            return this;
        }

    }

}
