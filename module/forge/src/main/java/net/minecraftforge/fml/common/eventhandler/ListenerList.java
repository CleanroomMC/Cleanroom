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

package net.minecraftforge.fml.common.eventhandler;

import com.cleanroommc.cleanroom.event.internal.ForgeCompiler;
import com.cleanroommc.cleanroom.event.internal.Hooks;
import com.cleanroommc.cleanroom.event.internal.Lane;
import com.cleanroommc.cleanroom.event.internal.Route;
import com.cleanroommc.cleanroom.event.internal.Space;
import com.cleanroommc.cleanroom.strata.event.EventRules;
import com.cleanroommc.cleanroom.util.ExposeToUserdev;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.annotation.Nullable;

/**
 * The listeners of one event hierarchy level. Each bus sees them through a {@link Lane} of a Cleanroom route, which
 * its scope's buses share.
 */
@ExposeToUserdev
public class ListenerList
{
    static final Object REGISTRY_LOCK = Route.LOCK;
    private static final List<ListenerList> allLists = new ArrayList<>();

    @Nullable
    private final ListenerList parent;

    // Indexed by busID and filled on first use
    private volatile Lane[] lanes = new Lane[0];
    // The event class whose posts this list delivers, for the events.json rules of that class
    @Nullable
    private volatile Class<?> eventType;

    public ListenerList()
    {
        this(null);
    }

    public ListenerList(@Nullable ListenerList parent)
    {
        this.parent = parent;
        synchronized (REGISTRY_LOCK)
        {
            allLists.add(this);
        }
    }

    /** Lanes are created on first use, so there is nothing to grow. */
    public static void resize(int max)
    {
    }

    public void resizeLists(int max)
    {
    }

    public static void clearBusID(int id)
    {
        synchronized (REGISTRY_LOCK)
        {
            for (ListenerList list : allLists)
            {
                Lane lane = list.existing(id);
                if (lane != null)
                    lane.route().clearLane(lane.index());
            }
        }
        Hooks.flush();
    }

    /** Drops every lane of a closed scope's bus, trimming arrays that end in empty slots. */
    public static void forget(int id)
    {
        synchronized (REGISTRY_LOCK)
        {
            for (ListenerList list : allLists)
            {
                Lane[] current = list.lanes;
                if (id >= current.length || current[id] == null)
                    continue;
                Lane[] next = current.clone();
                next[id] = null;
                int length = next.length;
                while (length > 0 && next[length - 1] == null)
                    length--;
                list.lanes = Arrays.copyOf(next, length);
            }
        }
    }

    public IEventListener[] getListeners(int id)
    {
        return lane(id).expose();
    }

    public void register(int id, EventPriority priority, IEventListener listener)
    {
        EventRules.track(listener);
        Lane lane = lane(id);
        lane.route().addForge(ForgeCompiler.priority(priority), lane.index(), listener);
    }

    public void unregister(int id, IEventListener listener)
    {
        Lane lane = existing(id);
        if (lane != null)
            lane.route().removeForge(listener, lane.index());
    }

    public static void unregisterAll(int id, IEventListener listener)
    {
        List<ListenerList> holders = Route.holders(Space.ofBus(id), listener);
        if (holders != null)
        {
            for (ListenerList list : holders)
                list.unregister(id, listener);
            return;
        }
        synchronized (REGISTRY_LOCK)
        {
            for (int index = 0; index < allLists.size(); index++)
            {
                ListenerList list = allLists.get(index);
                if (list.existing(id) != null)
                    list.unregister(id, listener);
            }
        }
        Hooks.flush();
    }

    @Nullable
    public Class<?> eventType()
    {
        return eventType;
    }

    void describe(Class<?> type)
    {
        if (eventType == null)
            eventType = type;
    }

    public Lane lane(int id)
    {
        Lane lane = existing(id);
        if (lane != null)
            return lane;
        synchronized (REGISTRY_LOCK)
        {
            lane = existing(id);
            if (lane == null)
            {
                Space space = Space.ofBus(id);
                // A closed scope gets an empty lane nothing keeps, since forget(id) already ran
                if (space.isClosed())
                    return space.forgeRoute(null, this).lane(0);
                Route route = space.base() == id
                    ? space.forgeRoute(parent == null ? null : parent.lane(id).route(), this)
                    : lane(space.base()).route();
                lane = route.lane(Space.laneOf(id));
                Lane[] next = Arrays.copyOf(lanes, Math.max(lanes.length, id + 1));
                next[id] = lane;
                lanes = next;
            }
            return lane;
        }
    }

    @Nullable
    private Lane existing(int id)
    {
        Lane[] current = lanes;
        return id < current.length ? current[id] : null;
    }
}
