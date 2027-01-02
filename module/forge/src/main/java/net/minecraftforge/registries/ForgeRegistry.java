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

package net.minecraftforge.registries;

import java.lang.reflect.Method;
import java.util.AbstractSet;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToIntFunction;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.apache.commons.lang3.Validate;

import com.google.common.base.Preconditions;
import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.BiMap;
import com.google.common.collect.HashBiMap;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.Iterators;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Multimap;
import com.google.common.collect.Sets;

import com.cleanroommc.cleanroom.util.WatchedBiMap;

import net.minecraft.item.crafting.IRecipe;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTTagString;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.event.RegistryEvent;
import net.minecraftforge.event.RegistryEvent.MissingMappings;
import net.minecraftforge.fml.common.FMLContainer;
import net.minecraftforge.fml.common.FMLLog;
import net.minecraftforge.fml.common.InjectedModContainer;
import net.minecraftforge.fml.common.Loader;
import net.minecraftforge.fml.common.ModContainer;

public class ForgeRegistry<V extends IForgeRegistryEntry<V>> implements IForgeRegistryInternal<V>, IForgeRegistryModifiable<V>
{
    public static final boolean DEBUG = Boolean.parseBoolean(System.getProperty("forge.debugRegistryEntries", "false"));
    private final RegistryManager stage;

    // Mods read and write these by reflection and mixins, so names, types and order stay. They are the maps of the
    // current contents, and direct writes to ids and names count as changes
    private BiMap<Integer, V> ids;
    private BiMap<ResourceLocation, V> names;

    private final Class<V> superType;

    private Map<ResourceLocation, ResourceLocation> aliases;

    final Map<ResourceLocation, ?> slaves = Maps.newHashMap();
    private final ResourceLocation defaultKey;

    private volatile Contents<V> contents;
    @Nullable
    private BiMap<ResourceLocation, Integer> localRecipeIds;
    /**
     * Where {@link #replaceAll} builds the next contents. Only its thread reads it.
     */
    @Nullable
    private Contents<V> staged;
    @Nullable
    private Thread stager;
    /**
     * Counts writes, so object holders and caches built from this registry can tell whether the contents changed.
     */
    private volatile int changes;
    private ById byId = new ById(-1, null);

    private final CreateCallback<V> create;
    private final AddCallback<V> add;
    private final ClearCallback<V> clear;
    private final ValidateCallback<V> validate;
    private final MissingFactory<V> missing;

    private BitSet availabilityMap;
    private Set<ResourceLocation> dummies;
    private Set<Integer> blocked;
    private Multimap<ResourceLocation, V> overrides;
    private BiMap<OverrideOwner, V> owners;

    private final DummyFactory<V> dummyFactory;
    private final boolean isDelegated;
    private final int min;
    private final int max;
    private final boolean allowOverrides;
    private final boolean isModifiable;

    boolean isFrozen = false;

    ForgeRegistry(Class<V> superType, ResourceLocation defaultKey, int min, int max, @Nullable CreateCallback<V> create, @Nullable AddCallback<V> add, @Nullable ClearCallback<V> clear, @Nullable ValidateCallback<V> validate, RegistryManager stage, boolean allowOverrides, boolean isModifiable, @Nullable DummyFactory<V> dummyFactory, @Nullable MissingFactory<V> missing)
    {
        this.stage = stage;
        this.superType = superType;
        this.defaultKey = defaultKey;
        this.min = min;
        this.max = max;
        publish(new Contents<>(max, superType == IRecipe.class));
        this.create = create;
        this.add = add;
        this.clear = clear;
        this.validate = validate;
        this.missing = missing;
        this.isDelegated = IForgeRegistryEntry.Impl.class.isAssignableFrom(superType); //TODO: Make this IDelegatedRegistryEntry?
        this.allowOverrides = allowOverrides;
        this.isModifiable = isModifiable;
        this.dummyFactory = dummyFactory;
        if (this.create != null)
            this.create.onCreate(this, stage);
    }

    @Override
    public void register(V value)
    {
        add(-1, value);
    }

    @Override
    public Iterator<V> iterator() {
        return new Iterator<V>()
        {
            final Contents<V> c = contents;
            final ById known = byId();

            int cur = -1;
            V next = null;
            { next(); }

            @Override
            public boolean hasNext()
            {
                return next != null;
            }

            @Override
            public V next()
            {
                V ret = next;
                do {
                    cur = c.availabilityMap.nextSetBit(cur + 1);
                    if (known.values != null && cur >= 0 && known.changes == changes)
                        next = (V) known.values[cur];
                    else
                        next = c.ids.get(cur);
                } while (next == null && cur != -1); // nextSetBit returns -1 when none is found
                return ret;
            }
            //TODO add remove support?
        };
    }

    // Holds values once the registry is iterated twice without a change, so iterating between additions stays cheap
    private ById byId()
    {
        ById known = this.byId;
        int now = this.changes;
        if (known.changes != now)
            this.byId = known = new ById(now, null);
        else if (known.values == null)
        {
            Object[] values = new Object[this.contents.availabilityMap.length()];
            this.contents.ids.forEach((id, value) -> {
                if (id >= 0 && id < values.length)
                    values[id] = value;
            });
            this.byId = known = new ById(now, values);
        }
        return known;
    }

    private record ById(int changes, @Nullable Object[] values) { }

    @Override
    public Class<V> getRegistrySuperType()
    {
        return superType;
    }

    @Override
    public void registerAll(@SuppressWarnings("unchecked") V... values)
    {
        for (V value : values)
            register(value);
    }

    @Override
    public boolean containsKey(ResourceLocation key)
    {
        return resolve(this.contents, key) != null;
    }

    @Override
    public boolean containsValue(V value)
    {
        Contents<V> c = this.contents;
        return c.names.containsValue(value);
    }

    @Override
    public V getValue(ResourceLocation key)
    {
        Contents<V> c = this.contents;
        V ret = resolve(c, key);
        return ret == null ? c.defaultValue : ret;
    }

    /**
     * The value of {@code key}, or of the first of its aliases that has one.
     */
    @Nullable
    private static <V> V resolve(Contents<V> c, ResourceLocation key)
    {
        V ret = c.names.get(key);
        while (ret == null && (key = c.aliases.get(key)) != null)
            ret = c.names.get(key);
        return ret;
    }

    @Override
    public ResourceLocation getKey(V value)
    {
        Contents<V> c = this.contents;
        ResourceLocation ret = c.names.inverse().get(value);
        return ret == null ? this.defaultKey : ret;
    }

    @Override
    public Set<ResourceLocation> getKeys()
    {
        return new Live<>(c -> c.names.keySet());
    }

    /**
     * @deprecated use {@link #getValuesCollection} to avoid copying
     */
    @Deprecated
    @Override
    public List<V> getValues()
    {
        Contents<V> c = this.contents;
        return ImmutableList.copyOf(c.names.values());
    }

    @Nonnull
    @Override
    public Collection<V> getValuesCollection()
    {
        return new Live<>(c -> c.names.values());
    }

    @Override
    public Set<Entry<ResourceLocation, V>> getEntries()
    {
        return new Live<>(c -> c.names.entrySet());
    }

    /**
     * A read-only view that follows {@link #replaceAll}, which swaps the contents it reads.
     */
    private final class Live<T> extends AbstractSet<T>
    {
        private final Function<Contents<V>, Set<T>> view;

        Live(Function<Contents<V>, Set<T>> view)
        {
            this.view = view;
        }

        @Override
        public Iterator<T> iterator()
        {
            return Iterators.unmodifiableIterator(this.view.apply(ForgeRegistry.this.contents).iterator());
        }

        @Override
        public int size()
        {
            return this.view.apply(ForgeRegistry.this.contents).size();
        }

        @Override
        public boolean contains(Object o)
        {
            return this.view.apply(ForgeRegistry.this.contents).contains(o);
        }
    }

    @SuppressWarnings("unchecked")
    @Override
    public <T> T getSlaveMap(ResourceLocation name, Class<T> type)
    {
        return (T)this.slaves.get(name);
    }

    @SuppressWarnings("unchecked")
    @Override
    public void setSlaveMap(ResourceLocation name, Object obj)
    {
        ((Map<ResourceLocation, Object>)this.slaves).put(name, obj);
    }

    public int getID(V value)
    {
        Contents<V> c = this.contents;
        return id(c, value, c.defaultValue);
    }

    public int getID(ResourceLocation name)
    {
        Contents<V> c = this.contents;
        return id(c, c.names.get(name), c.defaultValue);
    }

    private int getIDRaw(ResourceLocation name)
    {
        Contents<V> c = this.contents;
        return id(c, c.names.get(name), null);
    }

    private static <V> int id(Contents<V> c, @Nullable V value, @Nullable V fallback)
    {
        Integer ret = value == null ? null : c.ids.inverse().get(value);
        if (ret == null && fallback != null)
            ret = c.ids.inverse().get(fallback);
        return ret == null ? -1 : ret;
    }

    public V getValue(int id)
    {
        Contents<V> c = this.contents;
        V ret = c.ids.get(id);
        return ret == null ? c.defaultValue : ret;
    }

    void validateKey()
    {
        Contents<V> c = this.contents;
        if (this.defaultKey != null)
            Validate.notNull(c.defaultValue, "Missing default of ForgeRegistry: " + this.defaultKey + " Type: " + this.superType);
    }

    ForgeRegistry<V> copy(RegistryManager stage)
    {
        return new ForgeRegistry<V>(superType, defaultKey, min, max, create, add, clear, validate, stage, allowOverrides, isModifiable, dummyFactory, missing);
    }

    int add(int id, V value)
    {
        ModContainer mc = Loader.instance().activeModContainer();
        String owner = mc == null || (mc instanceof InjectedModContainer && ((InjectedModContainer)mc).wrappedContainer instanceof FMLContainer) ? null : mc.getModId().toLowerCase();
        return add(id, value, owner);
    }

    synchronized int add(int id, V value, String owner)
    {
        Contents<V> c = w();
        ResourceLocation key = value == null ? null : value.getRegistryName();
        Preconditions.checkNotNull(key, "Can't use a null-name for the registry, object %s.", value);
        Preconditions.checkNotNull(value, "Can't add null-object to the registry, name %s.", key);

        Integer reserved = c.recipeIds == null ? null : c.recipeIds.get(key);
        int idToUse = reserved == null ? id : reserved;
        if (reserved == null && (idToUse < 0 || c.availabilityMap.get(idToUse) ||
            c.recipeIds != null && c.recipeIds.containsValue(idToUse)))
        {
            // EnchantmentControl changes the only read of idToUse between min and max
            idToUse = c.nextFreeId(min);
        }

        if (idToUse > max)
            throw new RuntimeException(String.format("Invalid id %d - maximum id range exceeded.", idToUse));

        V oldEntry = getRaw(key);
        if (oldEntry == value) // already registered, return prev registration's id
        {
            FMLLog.bigWarning("Registry {}: The object {} has been registered twice for the same name {}.", this.superType.getSimpleName(), value, key);
            return c.ids.inverse().get(value);
        }
        if (oldEntry != null) // duplicate name
        {
            if (!this.allowOverrides)
                throw new IllegalArgumentException(String.format("The name %s has been registered twice, for %s and %s.", key, getRaw(key), value));
            if (owner == null)
                throw new IllegalStateException(String.format("Could not determine owner for the override on %s. Value: %s", key, value));
            if (DEBUG)
                FMLLog.log.debug("Registry {} Override: {} {} -> {}", this.superType.getSimpleName(), key, oldEntry, value);
            idToUse = c.ids.inverse().get(oldEntry);
        }

        Integer foundId = c.ids.inverse().get(value); //Is this ever possible to trigger with otherThing being different?
        if (foundId != null)
        {
            V otherThing = c.ids.get(foundId);
            throw new IllegalArgumentException(String.format("The object %s{%x} has been registered twice, using the names %s and %s. (Other object at this id is %s{%x})", value, System.identityHashCode(value), c.names.inverse().get(value), key, otherThing, System.identityHashCode(otherThing)));
        }

        if (isLocked())
            throw new IllegalStateException(String.format("The object %s (name %s) is being added too late.", value, key));

        if (defaultKey != null && defaultKey.equals(key))
        {
            if (c.defaultValue != null)
                throw new IllegalStateException(String.format("Attemped to override already set default value. This is not allowed: The object %s (name %s)", value, key));
            c.defaultValue = value;
        }

        c.names.put(key, value);
        c.ids.put(idToUse, value);
        c.availabilityMap.set(idToUse);
        if (c.recipeIds != null)
            c.recipeIds.put(key, idToUse);
        c.owners.put(new OverrideOwner(owner == null ? key.getNamespace() : owner, key), value);

        if (isDelegated)
        {
            getDelegate(value).setName(key);
            if (oldEntry != null)
            {
                if (!c.overrides.get(key).contains(oldEntry))
                    c.overrides.put(key, oldEntry);
                c.overrides.get(key).remove(value);
                if (this.stage == RegistryManager.ACTIVE)
                    getDelegate(oldEntry).changeReference(value);
            }
        }

        if (this.add != null)
            this.add.onAdd(this, this.stage, idToUse, value, oldEntry);

        if (c.dummies.remove(key) && DEBUG)
            FMLLog.log.debug("Registry {} Dummy Remove: {}", this.superType.getSimpleName(), key);

        if (DEBUG)
            FMLLog.log.trace("Registry {} add: {} {} {} (req. id {})", this.superType.getSimpleName(), key, idToUse, value, id);

        this.changes++;
        return idToUse;
    }

    private V getRaw(ResourceLocation key)
    {
        return resolve(writable(), key);
    }

    @Deprecated //Public for ByteByfUtils only!
    public V getRaw(int id)
    {
        Contents<V> c = this.contents;
        return c.ids.get(id);
    }

    synchronized void addAlias(ResourceLocation from, ResourceLocation to)
    {
        Contents<V> c = w();
        if (this.isLocked())
            throw new IllegalStateException(String.format("Attempted to register the alias %s -> %s to late", from, to));
        if (from.equals(to))
        {
            FMLLog.log.warn("Registry {} Ignoring invalid alias: {} -> {}", this.superType.getSimpleName(), from, to);
            return;
        }
        c.aliases.put(from, to);
        if (DEBUG)
            FMLLog.log.trace("Registry {} alias: {} -> {}", this.superType.getSimpleName(), from, to);
    }

    synchronized void addDummy(ResourceLocation key)
    {
        Contents<V> c = w();
        if (this.isLocked())
            throw new IllegalStateException(String.format("Attempted to register the dummy %s to late", key));
        c.dummies.add(key);
        if (DEBUG)
            FMLLog.log.trace("Registry {} dummy: {}", this.superType.getSimpleName(), key);
    }

    private RegistryDelegate<V> getDelegate(V thing)
    {
        if (isDelegated)
            return (RegistryDelegate<V>)((IForgeRegistryEntry.Impl<V>)thing).delegate;
        else
            throw new IllegalStateException("Tried to get existing delegate from registry that is not delegated.");
    }

    void resetDelegates()
    {
        Contents<V> c = this.contents;
        if (!this.isDelegated)
            return;

        for (V value : c.ids.values())
            getDelegate(value).changeReference(value);

        for (V value: c.overrides.values())
            getDelegate(value).changeReference(value);
    }

    V getDefault()
    {
        Contents<V> c = this.contents;
        return c.defaultValue;
    }

    boolean isDummied(ResourceLocation key)
    {
        Contents<V> c = this.contents;
        return c.dummies.contains(key);
    }


    // holds the lock so a replacement can't swap the contents between this check's lookups
    synchronized void validateContent(ResourceLocation registryName)
    {
        Contents<V> c = this.contents;
        try
        {
            Method method = BitSet.class.getDeclaredMethod("trimToSize");
            method.setAccessible(true);
            method.invoke(c.availabilityMap);
        }
        catch (Exception e)
        {
            //We don't care... Just a micro-optimization
        }

        for (V obj : this)
        {
            int id = getID(obj);
            ResourceLocation name = getKey(obj);

            // name lookup failed -> obj is not in the obj<->name map
            if (name == null)
                throw new IllegalStateException(String.format("Registry entry for %s %s, id %d, doesn't yield a name.", registryName, obj, id));

            // id is too high
            if (id > max)
                throw new IllegalStateException(String.format("Registry entry for %s %s, name %s uses the too large id %d.", registryName, obj, name, id));

            // id -> obj lookup is inconsistent
            if (getValue(id) != obj)
                throw new IllegalStateException(String.format("Registry entry for id %d, name %s, doesn't yield the expected %s %s.", id, name, registryName, obj));

            // name -> obj lookup is inconsistent
            if (getValue(name) != obj)
                throw new IllegalStateException(String.format("Registry entry for name %s, id %d, doesn't yield the expected %s %s.", name, id, registryName, obj));

            // name -> id lookup is inconsistent
            if (getID(name) != id)
                throw new IllegalStateException(String.format("Registry entry for name %s doesn't yield the expected id %d.", name, id));

            /*
            // entry is blocked, thus should be empty
            if (blockedIds.contains(id))
                throw new IllegalStateException(String.format("Registry entry for %s %s, id %d, name %s, marked as dangling.", registryName, obj, id, name));
             */

            // registry-specific validation
            if (this.validate != null)
                this.validate.onValidate(this, this.stage, id, name, obj);
        }
    }

    synchronized void sync(ResourceLocation name, ForgeRegistry<V> from)
    {
        Contents<V> c = w();
        if (DEBUG)
            FMLLog.log.debug("Registry {} Sync: {} -> {}", this.superType.getSimpleName(), this.stage.getName(), from.stage.getName());
        if (this == from)
            throw new IllegalArgumentException("Attempted to sync the same registry instance!");
        if (from.superType != this.superType)
            throw new IllegalArgumentException("Attempted to copy to incompatible registry: " + name + " " + from.superType + " -> " + this.superType);

        this.isFrozen = false;

        if (this.clear != null)
            this.clear.onClear(this, stage);

        /* -- Should never need to be copied
        this.defaultKey = from.defaultKey;
        this.max = from.max;
        this.min = from.min;
        */
        c.aliases.clear();
        from.contents.aliases.forEach(this::addAlias);

        c.ids.clear();
        c.names.clear();
        c.availabilityMap.clear(0, c.availabilityMap.length());
        c.defaultValue = null;
        c.overrides.clear();
        c.owners.clear();
        if (c.recipeIds != null)
        {
            if (localRecipeIds != null)
            {
                c.recipeIds.clear();
                c.recipeIds.putAll(localRecipeIds);
                localRecipeIds = null;
            }
            c.recipeIds.putAll(from.contents.recipeIds);
            c.recipeIds.values().forEach(c.availabilityMap::set);
        }

        boolean errored = false;

        for (Entry<ResourceLocation, V> entry : from.contents.names.entrySet())
        {
            List<V> overrides = Lists.newArrayList(from.contents.overrides.get(entry.getKey()));
            int id = from.getID(entry.getKey());
            if (overrides.isEmpty())
            {
                int realId = add(id, entry.getValue());
                if (id != realId && id != -1)
                {
                    FMLLog.log.warn("Registry {}: Object did not get ID it asked for. Name: {} Expected: {} Got: {}", this.superType.getSimpleName(), entry.getKey(), id, realId);
                    errored = true;
                }
            }
            else
            {
                overrides.add(entry.getValue());
                for (V value : overrides)
                {
                    OverrideOwner owner = from.contents.owners.inverse().get(value);
                    if (owner == null)
                    {
                        FMLLog.log.warn("Registry {}: Override did not have an associated owner object. Name: {} Value: {}", this.superType.getSimpleName(), entry.getKey(), value);
                        errored = true;
                        continue;
                    }
                    int realId = add(id, value, owner.owner);
                    if (id != realId && id != -1)
                    {
                        FMLLog.log.warn("Registry {}: Object did not get ID it asked for. Name: {} Expected: {} Got: {}", this.superType.getSimpleName(), entry.getKey(), id, realId);
                        errored = true;
                    }
                }
            }
        }

        //Needs to be below add so that dummies are persisted
        c.dummies.clear();
        from.contents.dummies.forEach(this::addDummy);

        if (errored)
            throw new RuntimeException("One of more entry values did not copy to the correct id. Check log for details!");
    }



    @Override
    public synchronized void clear()
    {
        Contents<V> c = w();
        if (!this.isModifiable)
            throw new UnsupportedOperationException("Attempted to clear a non-modifiable Forge Registry");

        if (this.isLocked())
            throw new IllegalStateException("Attempted to clear the registry to late.");

        if (this.clear != null)
            this.clear.onClear(this, stage);


        c.aliases.clear();
        c.dummies.clear();

        c.ids.clear();
        c.names.clear();
        c.availabilityMap.clear(0, c.availabilityMap.length());
        if (c.recipeIds != null)
            c.recipeIds.values().forEach(c.availabilityMap::set);
    }

    /**
     * Builds the registry from {@code values} aside and publishes it in one write, so other threads see either the old
     * contents or the new. Aliases carry over, and so does a dummy whose value comes back. Blocked ids don't, so a registry
     * holding any is refused. A registry with clear or add callbacks is refused too, because their effects would show
     * before the new contents.
     * <p>
     * Reads from any other thread see the old contents until every value is in. Writes from other threads wait until
     * the new contents are published, and then go into them.
     *
     * @param ids the numeric id of each value, as a server assigned them, or null to assign them here
     */
    public synchronized void replaceAll(Collection<V> values, @Nullable ToIntFunction<V> ids)
    {
        if (!this.isModifiable)
            throw new UnsupportedOperationException("Attempted to replace a non-modifiable Forge Registry");

        if (this.isLocked())
            throw new IllegalStateException("Attempted to replace the registry to late.");

        Contents<V> current = this.contents;
        if (!current.blocked.isEmpty())
            throw new IllegalStateException("Attempted to replace a registry holding blocked ids " + current.blocked + ", which replaceAll would drop.");

        if (this.clear != null || this.add != null)
            throw new IllegalStateException("Attempted to replace a registry with clear or add callbacks, which would run before the new contents are published.");

        Contents<V> next = new Contents<>(this.max, current.recipeIds != null);
        next.aliases.putAll(current.aliases);
        if (next.recipeIds != null && ids == null)
        {
            next.recipeIds.putAll(current.recipeIds);
            next.recipeIds.values().forEach(next.availabilityMap::set);
        }
        this.staged = next;
        this.stager = Thread.currentThread();
        try
        {
            for (V value : values)
            {
                if (ids == null)
                    register(value);
                else
                {
                    int id = ids.applyAsInt(value);
                    if (id < min || id > max || next.availabilityMap.get(id) || add(id, value) != id)
                        throw new IllegalArgumentException("Invalid replacement id " + id + " for " + value.getRegistryName());
                }
            }
        }
        finally
        {
            this.staged = null;
            this.stager = null;
        }
        for (ResourceLocation dummy : current.dummies)
        {
            V value = current.names.get(dummy);
            if (value != null && next.names.get(dummy) == value)
                next.dummies.add(dummy);
        }
        if (ids != null && localRecipeIds == null)
            localRecipeIds = current.recipeIds;
        publish(next);
        this.changes++;
    }

    private void publish(Contents<V> next)
    {
        this.ids = new WatchedBiMap<>(next.ids, () -> this.changes++);
        this.names = new WatchedBiMap<>(next.names, () -> this.changes++);
        this.aliases = next.aliases;
        this.availabilityMap = next.availabilityMap;
        this.dummies = next.dummies;
        this.blocked = next.blocked;
        this.overrides = next.overrides;
        this.owners = next.owners;
        this.contents = next;
    }

    public int changes()
    {
        return this.changes;
    }

    private Contents<V> w()
    {
        this.changes++;
        return writable();
    }

    private Contents<V> writable()
    {
        // writes wait on the registry's lock while another thread replaces, so only the stager sees the staged contents
        Contents<V> s = this.staged;
        return s != null && this.stager == Thread.currentThread() ? s : this.contents;
    }

    @Override
    public synchronized V remove(ResourceLocation key)
    {
        Contents<V> c = w();
        if (!this.isModifiable)
            throw new UnsupportedOperationException("Attempted to remove from a non-modifiable Forge Registry");

        if (this.isLocked())
            throw new IllegalStateException("Attempted to remove from the registry to late.");

        V value = c.names.remove(key);
        if (value != null)
        {
            Integer id = c.ids.inverse().remove(value);
            if (id == null)
                throw new IllegalStateException("Removed a entry that did not have an associated id: " + key + " " + value.toString() + " This should never happen unless hackery!");

            if (DEBUG)
                FMLLog.log.trace("Registry {} remove: {} {}", this.superType.getSimpleName(), key, id);
        }

        this.changes++;
        return value;
    }

    synchronized void block(int id)
    {
        Contents<V> c = w();
        c.blocked.add(id);
        c.availabilityMap.set(id);
    }

    @Override
    public boolean isLocked()
    {
        return this.isFrozen;
    }

    /**
     * Used to control the times where people can modify this registry.
     * Users should only ever register things in the Register<?> events!
     */
    public void freeze()
    {
        this.isFrozen = true;
    }

    public void unfreeze()
    {
        this.isFrozen = false;
    }

    RegistryEvent.Register<V> getRegisterEvent(ResourceLocation name)
    {
        return new RegistryEvent.Register<V>(name, this);
    }

    void dump(ResourceLocation name)
    {
        List<Integer> ids = Lists.newArrayList();
        getKeys().forEach(n -> ids.add(getID(n)));

        Collections.sort(ids);

        FMLLog.log.trace("Registry Name : {}", name);
        ids.forEach(id -> FMLLog.log.trace("  Registry: {} {} {}", id, getKey(getValue(id)), getValue(id)));
    }

    public synchronized void loadIds(Map<ResourceLocation, Integer> ids, Map<ResourceLocation, String> overrides, Map<ResourceLocation, Integer> missing, Map<ResourceLocation, Integer[]> remapped, ForgeRegistry<V> old, ResourceLocation name)
    {
        Contents<V> c = w();
        Map<ResourceLocation, String> ovs = Maps.newHashMap(overrides);
        for (Map.Entry<ResourceLocation, Integer> entry : ids.entrySet())
        {
            ResourceLocation itemName = entry.getKey();
            int newId = entry.getValue();
            int currId = old.getIDRaw(itemName);

            if (currId == -1)
            {
                FMLLog.log.info("Registry {}: Found a missing id from the world {}", this.superType.getSimpleName(), itemName);
                missing.put(itemName, newId);
                continue; // no block/item -> nothing to add
            }
            else if (currId != newId)
            {
                FMLLog.log.debug("Registry {}: Fixed {} id mismatch {}: {} (init) -> {} (map).", this.superType.getSimpleName(), name, itemName, currId, newId);
                remapped.put(itemName, new Integer[] {currId, newId});
            }

            V obj = old.getRaw(itemName);
            Preconditions.checkState(obj != null, "objectKey has an ID but no object. Reflection/ASM hackery? Registry bug?");

            List<V> lst = Lists.newArrayList(old.contents.overrides.get(itemName));
            String primaryName = null;
            if (old.contents.overrides.containsKey(itemName))
            {
                if (!overrides.containsKey(itemName))
                {
                    lst.add(obj);
                    obj = old.contents.overrides.get(itemName).iterator().next(); //Get the first one in the list, Which should be the first one registered
                    primaryName = old.contents.owners.inverse().get(obj).owner;
                }
                else
                    primaryName = overrides.get(itemName);
            }

            for (V value : lst)
            {
                OverrideOwner owner = old.contents.owners.inverse().get(value);
                if (owner == null)
                {
                    FMLLog.log.warn("Registry {}: Override did not have an associated owner object. Name: {} Value: {}", this.superType.getSimpleName(), entry.getKey(), value);
                    continue;
                }

                if (primaryName.equals(owner.owner))
                    continue;

                int realId = add(newId, value, owner.owner);
                if (newId != realId)
                    FMLLog.log.warn("Registry {}: Object did not get ID it asked for. Name: {} Expected: {} Got: {}", this.superType.getSimpleName(), entry.getKey(), newId, realId);
            }

            int realId = add(newId, obj, primaryName == null ? itemName.getNamespace() : primaryName);
            if (realId != newId)
                FMLLog.log.warn("Registry {}: Object did not get ID it asked for. Name: {} Expected: {} Got: {}", this.superType.getSimpleName(), entry.getKey(), newId, realId);
            ovs.remove(itemName);
        }

        for (Map.Entry<ResourceLocation, String> entry :  ovs.entrySet())
        {
            ResourceLocation itemName = entry.getKey();
            String owner = entry.getValue();
            String current = c.owners.inverse().get(this.getRaw(itemName)).owner;
            if (!owner.equals(current))
            {
                V _new = c.owners.get(new OverrideOwner(owner, itemName));
                if (_new == null)
                {
                    FMLLog.log.warn("Registry {}: Skipping override for {}, Unknown owner {}", this.superType.getSimpleName(), itemName, owner);
                    continue;
                }

                FMLLog.log.info("Registry {}: Activating override {} for {}", this.superType.getSimpleName(), owner, itemName);

                int newId = this.getID(itemName);
                int realId = this.add(newId, _new, owner);
                if (newId != realId)
                    FMLLog.log.warn("Registry {}: Object did not get ID it asked for. Name: {} Expected: {} Got: {}", this.superType.getSimpleName(), entry.getKey(), newId, realId);
            }
        }
    }

    synchronized boolean markDummy(ResourceLocation key, int id)
    {
        Contents<V> c = w();
        if (this.dummyFactory == null)
            return false;

        V dummy = this.dummyFactory.createDummy(key);
        if (DEBUG)
            FMLLog.log.debug("Registry Dummy Add: {} {} -> {}", key, id, dummy);

        //It was blocked before so we need to unset the blocking map
        c.availabilityMap.clear(id);
        if (this.containsKey(key))
        {
            //If the entry already exists, we need to delete it so we can add a dummy...
            V value = c.names.remove(key);
            if (value == null)
                throw new IllegalStateException("ContainsKey for " + key + " was true, but removing by name returned no value.. This should never happen unless hackery!");


            Integer oldid = c.ids.inverse().remove(value);
            if (oldid == null)
                throw new IllegalStateException("Removed a entry that did not have an associated id: " + key + " " + value.toString() + " This should never happen unless hackery!");

            if (oldid != id)
                FMLLog.log.debug("Registry {}: Dummy ID mismatch {} {} -> {}", this.superType.getSimpleName(), key, oldid, id);

            if (DEBUG)
                FMLLog.log.debug("Registry {} remove: {} {}", this.superType.getSimpleName(), key, oldid);
        }

        int realId = this.add(id, dummy);
        if (realId != id)
            FMLLog.log.warn("Registry {}: Object did not get ID it asked for. Name: {} Expected: {} Got: {}", this.superType.getSimpleName(), key, id, realId);
        c.dummies.add(key);

        return true;
    }

    //Public for tests
    public Snapshot makeSnapshot()
    {
        Contents<V> c = this.contents;
        Snapshot ret = new Snapshot();
        c.ids.forEach((id, value) -> {
            ResourceLocation key = c.names.inverse().get(value);
            ret.ids.put(key == null ? this.defaultKey : key, id);
        });
        ret.aliases.putAll(c.aliases);
        ret.blocked.addAll(c.blocked);
        ret.dummied.addAll(c.dummies);
        ret.overrides.putAll(getOverrideOwners(c));
        return ret;
    }

    Map<ResourceLocation, String> getOverrideOwners()
    {
        return getOverrideOwners(this.contents);
    }

    private Map<ResourceLocation, String> getOverrideOwners(Contents<V> c)
    {
        Map<ResourceLocation, String> ret = Maps.newHashMap();
        for (ResourceLocation key : c.overrides.keySet())
        {
            V obj = c.names.get(key);
            OverrideOwner owner = c.owners.inverse().get(obj);
            if (owner == null && DEBUG)
                FMLLog.log.debug("Registry {} {}: Invalid override {} {}", this.superType.getSimpleName(), this.stage.getName(), key, obj);
            ret.put(key, owner.owner);
        }
        return ret;
    }

    public static class Snapshot
    {
        public final Map<ResourceLocation, Integer> ids = Maps.newHashMap();
        public final Map<ResourceLocation, ResourceLocation> aliases = Maps.newHashMap();
        public final Set<Integer> blocked = Sets.newHashSet();
        public final Set<ResourceLocation> dummied = Sets.newHashSet();
        public final Map<ResourceLocation, String> overrides = Maps.newHashMap();

        public NBTTagCompound write()
        {
            NBTTagCompound data = new NBTTagCompound();

            NBTTagList ids = new NBTTagList();
            this.ids.entrySet().stream().sorted((o1, o2) -> o1.getKey().compareTo(o2.getKey())).forEach(e ->
            {
                NBTTagCompound tag = new NBTTagCompound();
                tag.setString("K", e.getKey().toString());
                tag.setInteger("V", e.getValue());
                ids.appendTag(tag);
            });
            data.setTag("ids", ids);

            NBTTagList aliases = new NBTTagList();
            this.aliases.entrySet().stream().sorted((o1, o2) -> o1.getKey().compareTo(o2.getKey())).forEach(e ->
            {
                NBTTagCompound tag = new NBTTagCompound();
                tag.setString("K", e.getKey().toString());
                tag.setString("V", e.getValue().toString());
                aliases.appendTag(tag);
            });
            data.setTag("aliases", aliases);

            NBTTagList overrides = new NBTTagList();
            this.overrides.entrySet().stream().sorted((o1, o2) -> o1.getKey().compareTo(o2.getKey())).forEach(e ->
            {
                NBTTagCompound tag = new NBTTagCompound();
                tag.setString("K", e.getKey().toString());
                tag.setString("V", e.getValue());
                overrides.appendTag(tag);
            });
            data.setTag("overrides", overrides);

            int[] blocked = this.blocked.stream().mapToInt(x->x).sorted().toArray();
            data.setIntArray("blocked", blocked);

            NBTTagList dummied = new NBTTagList();
            this.dummied.stream().sorted().forEach(e -> dummied.appendTag(new NBTTagString(e.toString())));
            data.setTag("dummied", dummied);

            return data;
        }

        public static Snapshot read(NBTTagCompound nbt)
        {
            Snapshot ret = new Snapshot();
            if (nbt == null)
            {
                return ret;
            }

            NBTTagList list = nbt.getTagList("ids", 10);
            list.forEach(e ->
            {
                NBTTagCompound comp = (NBTTagCompound)e;
                ret.ids.put(new ResourceLocation(comp.getString("K")), comp.getInteger("V"));
            });

            list = nbt.getTagList("aliases", 10);
            list.forEach(e ->
            {
                NBTTagCompound comp = (NBTTagCompound)e;
                String v = comp.getString("V");
                if (v.indexOf(':') == -1) //Forge Bug: https://github.com/MinecraftForge/MinecraftForge/issues/4894 TODO: Remove in 1.13
                {
                    ret.overrides.put(new ResourceLocation(comp.getString("K")), v);
                }
                else
                {
                    ResourceLocation aliask = new ResourceLocation(comp.getString("K"));
                    ResourceLocation aliasv = new ResourceLocation(v);
                    if (aliasv.equals(aliask))
                    {
                        FMLLog.log.warn("Found unrecoverable 4894 bugged alias/override: {} -> {}, skipping.", aliask, aliasv);
                    }
                    else
                    {
                        ret.aliases.put(aliask, aliasv);
                    }
                }
            });

            list = nbt.getTagList("overrides", 10);
            list.forEach(e ->
            {
                NBTTagCompound comp = (NBTTagCompound)e;
                ret.overrides.put(new ResourceLocation(comp.getString("K")), comp.getString("V"));
            });

            int[] blocked = nbt.getIntArray("blocked");
            for (int i : blocked)
            {
                ret.blocked.add(i);
            }

            list = nbt.getTagList("dummied", 10); //10 - NBTTagCompound, Old format. New format is String list. For now we will just merge the old and new. TODO: Remove in 1.13
            list.forEach(e -> ret.dummied.add(new ResourceLocation(((NBTTagCompound)e).getString("K"))));

            list = nbt.getTagList("dummied", 8); //8 - NBTTagString, New format, less redundant/verbose
            list.forEach(e -> ret.dummied.add(new ResourceLocation(((NBTTagString)e).getString())));

            return ret;
        }
    }

    public MissingMappings<?> getMissingEvent(ResourceLocation name, Map<ResourceLocation, Integer> map)
    {
        List<MissingMappings.Mapping<V>> lst = Lists.newArrayList();
        ForgeRegistry<V> pool = RegistryManager.ACTIVE.getRegistry(name);
        map.forEach((rl, id) -> lst.add(new MissingMappings.Mapping<V>(this, pool, rl, id)));
        return new MissingMappings<V>(name, this, lst);
    }

    void processMissingEvent(ResourceLocation name, ForgeRegistry<V> pool, List<MissingMappings.Mapping<V>> mappings, Map<ResourceLocation, Integer> missing, Map<ResourceLocation, Integer[]> remaps, Collection<ResourceLocation> defaulted, Collection<ResourceLocation> failed, boolean injectNetworkDummies)
    {
        FMLLog.log.debug("Processing missing event for {}:", name);
        int ignored = 0;

        for (MissingMappings.Mapping<V> remap : mappings)
        {
            MissingMappings.Action action = remap.getAction();

            if (action == MissingMappings.Action.REMAP)
            {
                // entry re-mapped, finish the registration with the new name/object, but the old id
                int currId = getID(remap.getTarget());
                ResourceLocation newName = pool.getKey(remap.getTarget());
                FMLLog.log.debug("  Remapping {} -> {}.", remap.key, newName);

                missing.remove(remap.key);
                //I don't think this will work, but I dont think it ever worked.. the item is already in the map with a different id... we want to fix that..
                int realId = this.add(remap.id, remap.getTarget());
                if (realId != remap.id)
                    FMLLog.log.warn("Registered object did not get ID it asked for. Name: {} Type: {} Expected: {} Got: {}", newName, this.getRegistrySuperType(), remap.id, realId);
                this.addAlias(remap.key, newName);


                if (currId != realId)
                {
                    FMLLog.log.info("  Fixed id mismatch {}: {} (init) -> {} (map).", newName, currId, realId);
                    remaps.put(newName, new Integer[] {currId, realId});
                }
            }
            else
            {
                // block item missing, warn as requested and block the id
                if (action == MissingMappings.Action.DEFAULT)
                {
                    V m = this.missing == null ? null : this.missing.createMissing(remap.key, injectNetworkDummies);
                    if (m == null)
                        defaulted.add(remap.key);
                    else
                        this.add(remap.id, m, remap.key.getNamespace());
                }
                else if (action == MissingMappings.Action.IGNORE)
                {
                    FMLLog.log.debug("  Ignoring {}", remap.key);
                    ignored++;
                }
                else if (action == MissingMappings.Action.FAIL)
                {
                    FMLLog.log.debug("  Failing {}!", remap.key);
                    failed.add(remap.key);
                }
                else if (action == MissingMappings.Action.WARN)
                {
                    FMLLog.log.warn("  {} may cause world breakage!", remap.key);
                }
                this.block(remap.id);
            }
        }

        if (failed.isEmpty() && ignored > 0)
            FMLLog.log.debug("There were {} missing mappings that have been ignored", ignored);
    }

    /**
     * Everything {@link #replaceAll} swaps at once, so a reader never sees half of a replacement.
     */
    private static final class Contents<V>
    {
        final BiMap<Integer, V> ids = HashBiMap.create();
        final BiMap<ResourceLocation, V> names = HashBiMap.create();
        @Nullable
        final BiMap<ResourceLocation, Integer> recipeIds;
        final Map<ResourceLocation, ResourceLocation> aliases = Maps.newHashMap();
        final BitSet availabilityMap;
        final Set<ResourceLocation> dummies = Sets.newHashSet();
        final Set<Integer> blocked = Sets.newHashSet();
        final Multimap<ResourceLocation, V> overrides = ArrayListMultimap.create();
        final BiMap<OverrideOwner, V> owners = HashBiMap.create();

        V defaultValue = null;

        Contents(int max, boolean stableRecipeIds)
        {
            this.availabilityMap = new BitSet(Math.min(max + 1, 0x0FFF));
            this.recipeIds = stableRecipeIds ? HashBiMap.create() : null;
        }

        int nextFreeId(int from)
        {
            int id = this.availabilityMap.nextClearBit(from);
            while (this.recipeIds != null && this.recipeIds.containsValue(id))
                id = this.availabilityMap.nextClearBit(id + 1);
            return id;
        }
    }

    private static class OverrideOwner
    {
        final String owner;
        final ResourceLocation key;
        private OverrideOwner(String owner, ResourceLocation key)
        {
            this.owner = owner;
            this.key = key;
        }

        public boolean equals(Object o)
        {
            if (this == o)
                return true;

            if (!(o instanceof OverrideOwner))
                return false;

            OverrideOwner oo = (OverrideOwner)o;
            return this.owner.equals(oo.owner) && this.key.equals(oo.key);
        }

        public int hashCode()
        {
            return 31 * this.key.hashCode() + this.owner.hashCode();
        }
    }
}
