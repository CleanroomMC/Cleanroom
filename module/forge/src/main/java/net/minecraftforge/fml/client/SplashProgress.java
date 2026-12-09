/*
 * Minecraft Forge
 * Copyright (c) 2016-2020.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation version 2.1
 * of the License.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301  USA
 */

package net.minecraftforge.fml.client;

import com.cleanroommc.cleanroom.boot.splash.Splash;
import com.cleanroommc.cleanroom.client.sdl.SplashContext;
import com.cleanroommc.cleanroom.util.HideFromUserdev;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.util.ResourceLocation;

import org.lwjgl.LWJGLException;

/**
 * Passes old mods' calls to {@link SplashContext}, which Minecraft calls itself.
 */
@Deprecated
@HideFromUserdev(replacement = "com.cleanroommc.cleanroom.client.sdl.SplashContext")
public class SplashProgress
{
    // Universal Tweaks shadows this
    private static int max_texture_size = -1;
    // MCEF, MCHeli and HBM read these by reflection to decide whether to pause, which does nothing once loading is over
    private static boolean enabled = SplashContext.loading();
    private static Thread thread = enabled ? Thread.currentThread() : null;

    public static void start() {}

    public static int getMaxTextureSize()
    {
        return SplashContext.maxTextureSize();
    }

    public static void pause()
    {
        SplashContext.pause();
    }

    public static void resume()
    {
        SplashContext.resume();
    }

    public static void finish()
    {
        SplashContext.finish();
        enabled = false;
    }

    public static void drawVanillaScreen(TextureManager renderEngine) throws LWJGLException
    {
        if (!Splash.showing())
        {
            Minecraft.getMinecraft().drawSplashScreen(renderEngine);
        }
    }

    public static void clearVanillaResources(TextureManager renderEngine, ResourceLocation mojangLogo)
    {
        renderEngine.deleteTexture(mojangLogo);
    }
}
