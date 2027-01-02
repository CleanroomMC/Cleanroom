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

package net.minecraftforge.fml.common;

import java.util.List;

import javax.annotation.Nullable;

import com.cleanroommc.cleanroom.mod.Mods;
import com.cleanroommc.cleanroom.mod.forge.ForgeLifecycle;
import com.cleanroommc.cleanroom.util.HideFromUserdev;
import com.google.common.collect.BiMap;
import com.google.common.collect.ImmutableBiMap;
import com.google.common.collect.ListMultimap;
import com.google.common.eventbus.EventBus;

import net.minecraftforge.fml.common.LoaderState.ModState;
import net.minecraftforge.fml.common.event.FMLEvent;

/**
 * Delegates lifecycle state queries to {@link ForgeLifecycle}. Passes run from {@code ModLoading}, so the
 * members that sent events or moved the state do nothing. Mods' mixins still target them, and
 * {@code distributeStateMessage} is still called where Forge called it, before the handlers of each event.
 *
 * @deprecated use {@link Mods}
 */
@Deprecated
@HideFromUserdev(replacement = "com.cleanroommc.cleanroom.mod.Mods")
public class LoadController
{
    private final ForgeLifecycle lifecycle;

    // mods' mixins shadow it
    private Loader loader;
    // mods' mixins shadow it
    private ModContainer activeContainer;

    // FTBLib reads it by reflection
    private final ListMultimap<String, ModContainer> packageOwners;

    public LoadController(Loader loader)
    {
        this.loader = loader;
        this.lifecycle = new ForgeLifecycle(this, mod -> activeContainer = mod);
        this.packageOwners = lifecycle.packageOwners();
        loader.controller(this);
    }

    public void distributeStateMessage(LoaderState state, Object... eventData)
    {
    }

    public void transition(LoaderState desiredState, boolean forceState)
    {
    }

    @Deprecated // TODO remove in 1.13
    public void checkErrorsAfterAvailable()
    {
    }

    @Deprecated // TODO remove in 1.13
    public void checkErrors()
    {
    }

    @Nullable
    public ModContainer activeContainer()
    {
        ModContainer mod = lifecycle.dispatching();
        if (mod == null && lifecycle.mirrors())
        {
            mod = activeContainer;
        }
        return mod != null ? mod : findActiveContainerFromStack();
    }

    void forceActiveContainer(@Nullable ModContainer container)
    {
        lifecycle.setActive(container);
    }

    public void propogateStateMessage(FMLEvent stateEvent)
    {
    }

    /**
     * Called while a mod constructs, before its handlers are read. ZenUtils' mixin adds script handlers to the mod after
     * the post, which reaches nobody.
     */
    void sendEventToModContainer(FMLEvent stateEvent, ModContainer mc)
    {
        new EventBus().post(stateEvent);
    }

    public ImmutableBiMap<ModContainer, Object> buildModObjectList()
    {
        return lifecycle.buildModObjectList();
    }

    public void errorOccurred(ModContainer modContainer, Throwable exception)
    {
        throw lifecycle.errorOccurred(modContainer, exception);
    }

    public void printModStates(StringBuilder ret)
    {
        lifecycle.printModStates(ret);
    }

    public List<ModContainer> getActiveModList()
    {
        return lifecycle.active();
    }

    public ModState getModState(ModContainer selectedMod)
    {
        return lifecycle.state(selectedMod);
    }

    public void distributeStateMessage(Class<?> customEvent)
    {
    }

    public BiMap<ModContainer, Object> getModObjectList()
    {
        return lifecycle.objects();
    }

    public boolean isInState(LoaderState state)
    {
        return lifecycle.state() == state;
    }

    boolean hasReachedState(LoaderState state)
    {
        return lifecycle.hasReachedState(state);
    }

    @Nullable
    private ModContainer findActiveContainerFromStack()
    {
        return lifecycle.fromStack();
    }

    @Nullable
    public List<ModContainer> getPackageOwners(String pkg)
    {
        return lifecycle.packageOwners(pkg);
    }

    LoaderState getState()
    {
        return lifecycle.state();
    }
}
