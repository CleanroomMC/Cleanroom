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

package net.minecraftforge.fml.common.asm.transformers.deobf;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.util.ExposeToUserdev;
import net.minecraft.launchwrapper.LaunchClassLoader;
import net.minecraftforge.fml.common.FMLLog;

import org.apache.commons.io.IOUtils;
import org.objectweb.asm.commons.Remapper;

import com.google.common.base.Strings;
import com.google.common.collect.BiMap;
import com.google.common.collect.ImmutableBiMap;
import com.google.common.collect.ImmutableBiMap.Builder;
import com.google.common.collect.ImmutableSet;
import com.google.common.io.CharSource;
import com.google.common.io.Files;
import org.spongepowered.asm.obfuscation.mapping.remap.Unmapper;

import javax.annotation.Nullable;

/**
 * Renames by FML's srg mappings. A member resolves by walking its owner's supertypes at lookup time, so nothing is
 * copied per class. The hierarchy comes from the code index, and from {@link #mergeSuperMaps} for classes it doesn't
 * hold. The mappings are fixed once loaded, and lookups are safe from any thread.
 */
@ExposeToUserdev
public class FMLDeobfuscatingRemapper extends Remapper implements Unmapper {
    public static final FMLDeobfuscatingRemapper INSTANCE = new FMLDeobfuscatingRemapper();

    private static final String[] NO_PARENTS = new String[0];

    private BiMap<String, String> classNameBiMap;
    private BiMap<String, String> inverseClassNameBiMap;
    /** by owner and name, with the field's descriptor when the code index knows it */
    private MemberTable fields;
    /** by owner, name and descriptor */
    private MemberTable methods;
    /** member names some mapping holds, so a name outside them maps to itself without a lookup */
    private Set<String> fieldNames;
    private Set<String> methodNames;

    /**
     * Fields a renamed class declares with a descriptor its mappings don't record, by owner then name. They hide a
     * supertype's field of the same name and descriptor.
     */
    private final Map<String, Map<String, Set<String>>> declaredFields = new ConcurrentHashMap<>();
    /** each class's superclass then interfaces, as they load before any transformer */
    private final Map<String, String[]> parents = new ConcurrentHashMap<>();
    /** field descriptors by owner then name, for {@link #getStaticFieldType} */
    private final Map<String, Map<String, String>> fieldDescriptions = new ConcurrentHashMap<>();

    /** every renamed member by name alone, built on first use */
    @Nullable
    private volatile Map<String, String> memberNames;

    private FMLDeobfuscatingRemapper()
    {
        classNameBiMap = ImmutableBiMap.of();
        inverseClassNameBiMap = classNameBiMap.inverse();
        fields = MemberTable.EMPTY;
        methods = MemberTable.EMPTY;
        fieldNames = Set.of();
        methodNames = Set.of();
    }

    public void setup(File mcDir, LaunchClassLoader classLoader, String deobfFileName, boolean liveEnv)
    {
        List<String> srgList = List.of();
        try
        {
            final String gradleStartProp = System.getProperty("net.minecraftforge.gradle.GradleStart.srg.srg-mcp");

            if (liveEnv && Strings.isNullOrEmpty(gradleStartProp))
            {
                try (InputStream inputStream = getClass().getResourceAsStream(deobfFileName)) {
                    srgList = IOUtils.readLines(inputStream, StandardCharsets.UTF_8);
                }
                FMLLog.log.debug("Loading deobfuscation resource {} with {} records", deobfFileName, srgList.size());
            } else if (Strings.isNullOrEmpty(gradleStartProp))
            {
                // a dev launch outside the Gradle runs, so mods' reflection names stay unmapped
                FMLLog.log.warn("No srg to mcp mappings given, the remapper maps nothing");
            } else
            {
                srgList = Files.readLines(new File(gradleStartProp), StandardCharsets.UTF_8);
                FMLLog.log.debug("Loading deobfuscation resource {} with {} records", gradleStartProp, srgList.size());
            }
        }
        catch (IOException | NullPointerException ioe)
        {
            FMLLog.log.error("An error occurred loading the deobfuscation map data", ioe);
        }
        load(srgList);
    }

    /**
     * Reads srg lines, a class as {@code obf deobf}, then its members indented under it, a field as {@code obf deobf} and
     * a method as {@code obf descriptor deobf}.
     */
    private void load(List<String> srgList)
    {
        parents.clear();
        fieldDescriptions.clear();
        declaredFields.clear();
        memberNames = null;

        // the same names and descriptors repeat across thousands of lines, so each is kept once
        Map<String, String> pool = new HashMap<>();
        MemberTable.Entries fieldEntries = new MemberTable.Entries(false);
        MemberTable.Entries methodEntries = new MemberTable.Entries(true);
        Set<String> mappedFields = new HashSet<>();
        Set<String> mappedMethods = new HashSet<>();
        Builder<String, String> builder = ImmutableBiMap.builder();
        String cl = "";
        Map<String, String> clFields = null;
        String[] parts = new String[3];
        for (String line : srgList)
        {
            int count = split(line, parts);
            if (count < 2)
            {
                continue;
            }
            for (int i = 0; i < Math.min(count, parts.length); i++)
            {
                String pooled = pool.putIfAbsent(parts[i], parts[i]);
                if (pooled != null)
                {
                    parts[i] = pooled;
                }
            }
            if (!line.startsWith("\t") && count == 2)
            {
                builder.put(parts[0], parts[1]);
                cl = parts[0];
                clFields = null;
            }
            else if (count == 3)
            {
                methodEntries.add(cl, parts[0], parts[1], parts[2]);
                mappedMethods.add(parts[0]);
            }
            else if (count == 2)
            {
                if (clFields == null)
                {
                    clFields = readFieldDescriptions(cl);
                }
                String fieldType = clFields.get(parts[0]);
                // We might be in mcp named land, where in fact the name is "new"
                if (fieldType == null) fieldType = clFields.get(parts[1]);
                if (fieldType != null)
                {
                    String pooled = pool.putIfAbsent(fieldType, fieldType);
                    fieldType = pooled == null ? fieldType : pooled;
                }
                fieldEntries.add(cl, parts[0], fieldType, parts[1]);
                mappedFields.add(parts[0]);
            }
        }
        classNameBiMap = builder.build();
        inverseClassNameBiMap = classNameBiMap.inverse();
        fields = fieldEntries.build();
        methods = methodEntries.build();
        fieldNames = mappedFields;
        methodNames = mappedMethods;
    }

    /**
     * Splits on spaces and drops the leading tab of a member line.
     *
     * @return how many parts were read, more than {@code parts} holds when the line has more
     */
    private static int split(String line, String[] parts)
    {
        int count = 0;
        int length = line.length();
        int i = 0;
        while (i < length)
        {
            char c = line.charAt(i);
            if (c == ' ' || c == '\t')
            {
                i++;
                continue;
            }
            int end = i;
            while (end < length && line.charAt(end) != ' ' && line.charAt(end) != '\t')
            {
                end++;
            }
            if (count < parts.length)
            {
                parts[count] = line.substring(i, end);
            }
            count++;
            i = end;
        }
        return count;
    }

    public boolean isRemappedClass(String className)
    {
        return !map(className).equals(className);
    }

    private static Map<String, String> readFieldDescriptions(String owner)
    {
        SourceIndex index = SourceIndex.current();
        ClassInfo info = index == null ? null : index.info(owner);
        if (info == null)
        {
            return Map.of();
        }
        Map<String, String> descriptions = new HashMap<>();
        for (ClassInfo.Member field : info.fields())
        {
            descriptions.put(field.name(), field.descriptor());
        }
        return descriptions;
    }

    String mapMemberFieldName(String owner, String name, String desc)
    {
        if (classNameBiMap.isEmpty() || !fieldNames.contains(name))
        {
            return name;
        }
        int entry = fields.find(owner, name, null);
        if (entry < 0 || !desc.equals(fields.descriptor(entry)))
        {
            declaredFields.computeIfAbsent(owner, k -> new ConcurrentHashMap<>())
                .computeIfAbsent(name, k -> ConcurrentHashMap.newKeySet())
                .add(desc);
        }
        return entry < 0 ? name : fields.mapped(entry);
    }

    @Override
    public String mapFieldName(String owner, String name, @Nullable String desc)
    {
        if (classNameBiMap.isEmpty() || !fieldNames.contains(name))
        {
            return name;
        }
        // a field resolves by name and descriptor first, then by name alone when no descriptor matches
        String mapped = desc == null ? null : resolveField(owner, name, desc);
        if (mapped == null)
        {
            mapped = resolveField(owner, name, null);
        }
        return mapped == null ? name : mapped;
    }

    /**
     * The class's own field, else its interfaces' from last to first, then its superclass's, each resolved the same way.
     *
     * @param desc null to match a field by name alone
     */
    @Nullable
    private String resolveField(String owner, String name, @Nullable String desc)
    {
        int entry = fields.find(owner, name, null);
        if (entry >= 0 && (desc == null || desc.equals(fields.descriptor(entry))))
        {
            return fields.mapped(entry);
        }
        if (declares(owner, name, desc))
        {
            return entry < 0 ? name : fields.mapped(entry);
        }
        String[] supertypes = parents(owner);
        for (int i = supertypes.length - 1; i >= 0; i--)
        {
            String mapped = resolveField(supertypes[i], name, desc);
            if (mapped != null)
            {
                return mapped;
            }
        }
        return null;
    }

    private boolean declares(String owner, String name, @Nullable String desc)
    {
        // the class may not be renamed yet, but the code index already holds its fields
        if (desc != null && desc.equals(fieldDescriptions.computeIfAbsent(owner, FMLDeobfuscatingRemapper::readFieldDescriptions).get(name)))
        {
            return true;
        }
        Map<String, Set<String>> declared = declaredFields.get(owner);
        if (declared == null)
        {
            return false;
        }
        Set<String> descs = declared.get(name);
        return descs != null && (desc == null || descs.contains(desc));
    }

    @Override
    public String map(String typeName)
    {
        if (classNameBiMap.isEmpty())
        {
            return typeName;
        }
        String mapped = classNameBiMap.get(typeName);
        if (mapped != null)
        {
            return mapped;
        }
        int dollarIdx = typeName.lastIndexOf('$');
        if (dollarIdx > -1)
        {
            String outer = typeName.substring(0, dollarIdx);
            String mappedOuter = map(outer);
            return mappedOuter == outer ? typeName : mappedOuter + typeName.substring(dollarIdx);
        }
        return typeName;
    }

    public String unmap(String typeName)
    {
        if (classNameBiMap.isEmpty())
        {
            return typeName;
        }
        String unmapped = inverseClassNameBiMap.get(typeName);
        if (unmapped != null)
        {
            return unmapped;
        }
        int dollarIdx = typeName.lastIndexOf('$');
        if (dollarIdx > -1)
        {
            String outer = typeName.substring(0, dollarIdx);
            String unmappedOuter = unmap(outer);
            return unmappedOuter == outer ? typeName : unmappedOuter + typeName.substring(dollarIdx);
        }
        return typeName;
    }

    @Override
    public String mapMethodName(String owner, String name, String desc)
    {
        if (classNameBiMap.isEmpty() || !methodNames.contains(name))
        {
            return name;
        }
        String mapped = resolveMethod(owner, name, desc);
        return mapped == null ? name : mapped;
    }

    @Override
    @Nullable
    public String mapSignature(String signature, boolean typeSignature)
    {
        // JDT decorates some lambdas with this and SignatureReader chokes on it
        if (signature != null && signature.contains("!*"))
        {
            return null;
        }
        return super.mapSignature(signature, typeSignature);
    }

    /**
     * The class's own method, else its interfaces' from last to first, then its superclass's, each resolved the same way.
     */
    @Nullable
    private String resolveMethod(String owner, String name, String desc)
    {
        int entry = methods.find(owner, name, desc);
        if (entry >= 0)
        {
            return methods.mapped(entry);
        }
        String[] supertypes = parents(owner);
        for (int i = supertypes.length - 1; i >= 0; i--)
        {
            String mapped = resolveMethod(supertypes[i], name, desc);
            if (mapped != null)
            {
                return mapped;
            }
        }
        return null;
    }

    private String[] parents(String name)
    {
        String[] known = parents.get(name);
        if (known != null)
        {
            return known;
        }
        String superName = null;
        String[] interfaces = NO_PARENTS;
        SourceIndex index = SourceIndex.current();
        ClassInfo.Header header = index == null ? null : index.header(name);
        if (header != null)
        {
            superName = header.superName();
            interfaces = header.interfaces().toArray(NO_PARENTS);
        }
        known = supertypes(superName, interfaces);
        String[] raced = parents.putIfAbsent(name, known);
        return raced == null ? known : raced;
    }

    private String[] supertypes(@Nullable String superName, String[] interfaces)
    {
        // a class whose superclass is missing on this side still inherits from its interfaces
        String[] supertypes;
        if (Strings.isNullOrEmpty(superName))
        {
            if (interfaces.length == 0)
            {
                return NO_PARENTS;
            }
            supertypes = interfaces.clone();
        }
        else
        {
            supertypes = new String[interfaces.length + 1];
            supertypes[0] = superName;
            System.arraycopy(interfaces, 0, supertypes, 1, interfaces.length);
        }
        // the walk then finds owners by identity, which skips comparing their characters
        for (int i = 0; i < supertypes.length; i++)
        {
            supertypes[i] = methods.canonical(fields.canonical(supertypes[i]));
        }
        return supertypes;
    }

    /**
     * Records the supertypes of a class as it is renamed, for a class no source holds.
     */
    public void mergeSuperMaps(String name, @Nullable String superName, String[] interfaces)
    {
        parents.put(name, supertypes(superName, interfaces));
    }

    public Set<String> getObfedClasses()
    {
        return ImmutableSet.copyOf(classNameBiMap.keySet());
    }

    @Nullable
    public String getStaticFieldType(String oldType, String oldName, String newType, String newName)
    {
        // the code index holds the names a class is stored under, so obfuscated ones in production
        String owner = unmap(newType);
        Map<String, String> descriptions = fieldDescriptions.computeIfAbsent(owner, FMLDeobfuscatingRemapper::readFieldDescriptions);
        String description = descriptions.get(newName);
        if (description != null)
        {
            return description;
        }
        String stored = fields.unmapped(owner, newName);
        return stored == null ? null : descriptions.get(stored);
    }

    /**
     * @return the field and method names some mapping gives a different name
     */
    public Set<String> getRenamedMemberNames()
    {
        Set<String> renamed = new HashSet<>();
        fields.collectRenamed(renamed);
        methods.collectRenamed(renamed);
        return renamed;
    }

    /**
     * The name some mapping gives the field or method called {@code name}, whatever its owner. Srg names are unique, so
     * this maps an srg name to its mcp name in a dev environment, for mods that only know a member's name.
     * Obfuscated names repeat across owners, so one of up to two characters with several targets maps to itself.
     */
    public String mapMemberName(String name)
    {
        Map<String, String> names = memberNames;
        if (names == null)
        {
            names = new HashMap<>();
            fields.collectMapped(names);
            methods.collectMapped(names);
            fields.removeAmbiguous(names);
            methods.removeAmbiguous(names);
            memberNames = names;
        }
        return names.getOrDefault(name, name);
    }

    /**
     * The obfuscated name of the field or method that {@code owner} declares or inherits under {@code mapped}.
     *
     * @param owner an obfuscated class name
     */
    @Nullable
    public String unmapMemberName(String owner, String mapped, boolean method)
    {
        String name = (method ? methods : fields).unmapped(owner, mapped);
        if (name != null)
        {
            return name;
        }
        for (String parent : parents(owner))
        {
            name = unmapMemberName(parent, mapped, method);
            if (name != null)
            {
                return name;
            }
        }
        return null;
    }

    /**
     * Members behind open-addressed tables, so an entry costs a few array slots and a lookup allocates nothing. Owners
     * have a small table of their own, and each owner's members sit in their own run of slots, so a lookup reads little
     * memory. Fields are keyed by owner and name, since srg names a field once per class.
     */
    private static final class MemberTable
    {
        static final MemberTable EMPTY = new Entries(false).build();

        private static final int OWNER_STRIDE = 4;
        private static final int MEMBER_STRIDE = 3;

        private final boolean byDescriptor;
        private final String[] owners;
        /** an owner's hash, its index plus one, then where its run starts in {@link #memberSlots} and the mask over it */
        private final int[] ownerSlots;
        /** each entry's name, descriptor and mapped name, side by side so a hit reads one place */
        private final String[] members;
        /** pairs of a member's hash and its entry index plus one, so a probe rejects most keys without reading them */
        private final int[] memberSlots;

        private MemberTable(boolean byDescriptor, String[] owners, int[] ownerSlots, String[] members, int[] memberSlots)
        {
            this.byDescriptor = byDescriptor;
            this.owners = owners;
            this.ownerSlots = ownerSlots;
            this.members = members;
            this.memberSlots = memberSlots;
        }

        // obfuscated names are short, so their hashes need mixing before linear probing spreads them
        private static int mix(int h)
        {
            h *= 0x85EBCA6B;
            return h ^ (h >>> 15);
        }

        private int memberHash(String name, @Nullable String desc)
        {
            return mix(byDescriptor ? name.hashCode() * 0x9E3779B9 + desc.hashCode() : name.hashCode());
        }

        /**
         * @return the offset of the owner's slot, else the complement of the free one's
         */
        private static int findOwner(String[] owners, int[] slots, int hash, String owner)
        {
            // Also clears the low bits, so a probe always lands on the start of a slot
            int mask = slots.length - OWNER_STRIDE;
            for (int at = (hash * OWNER_STRIDE) & mask; ; at = (at + OWNER_STRIDE) & mask)
            {
                int index = slots[at + 1] - 1;
                if (index < 0)
                {
                    return ~at;
                }
                if (slots[at] == hash && owners[index].equals(owner))
                {
                    return at;
                }
            }
        }

        /**
         * @return the entry, else the complement of the free slot pair's offset in the run
         */
        private int findMember(int start, int mask, int hash, String name, @Nullable String desc)
        {
            for (int at = (hash << 1) & mask; ; at = (at + 2) & mask)
            {
                int entry = memberSlots[start + at + 1] - 1;
                if (entry < 0)
                {
                    return ~at;
                }
                int base = entry * MEMBER_STRIDE;
                if (memberSlots[start + at] == hash && members[base].equals(name) &&
                    (!byDescriptor || members[base + 1].equals(desc)))
                {
                    return entry;
                }
            }
        }

        /**
         * @return the instance this table holds for {@code owner}, else {@code owner}
         */
        String canonical(String owner)
        {
            int at = findOwner(owners, ownerSlots, mix(owner.hashCode()), owner);
            return at < 0 ? owner : owners[ownerSlots[at + 1] - 1];
        }

        /**
         * @param desc ignored for fields
         * @return the entry, or -1 when there is none
         */
        int find(String owner, String name, @Nullable String desc)
        {
            int at = findOwner(owners, ownerSlots, mix(owner.hashCode()), owner);
            if (at < 0)
            {
                return -1;
            }
            return Math.max(-1, findMember(ownerSlots[at + 2], ownerSlots[at + 3], memberHash(name, desc), name, desc));
        }

        @Nullable
        String descriptor(int entry)
        {
            return members[entry * MEMBER_STRIDE + 1];
        }

        String mapped(int entry)
        {
            return members[entry * MEMBER_STRIDE + 2];
        }

        void collectRenamed(Set<String> into)
        {
            for (int base = 0; base < members.length; base += MEMBER_STRIDE)
            {
                if (!members[base].equals(members[base + 2]))
                {
                    into.add(members[base]);
                }
            }
        }

        void collectMapped(Map<String, String> into)
        {
            for (int base = 0; base < members.length; base += MEMBER_STRIDE)
            {
                if (!members[base].equals(members[base + 2]))
                {
                    into.put(members[base], members[base + 2]);
                }
            }
        }

        void removeAmbiguous(Map<String, String> from)
        {
            for (int base = 0; base < members.length; base += MEMBER_STRIDE)
            {
                String name = members[base];
                if (name.length() <= 2 && !members[base + 2].equals(from.get(name)))
                {
                    from.remove(name);
                }
            }
        }

        /**
         * @return the name of {@code owner}'s entry that maps to {@code mapped}, else null
         */
        @Nullable
        String unmapped(String owner, String mapped)
        {
            int at = findOwner(owners, ownerSlots, mix(owner.hashCode()), owner);
            if (at < 0)
            {
                return null;
            }
            int start = ownerSlots[at + 2];
            int end = start + ownerSlots[at + 3] + 2;
            for (int slot = start; slot < end; slot += 2)
            {
                int entry = memberSlots[slot + 1] - 1;
                if (entry >= 0 && members[entry * MEMBER_STRIDE + 2].equals(mapped))
                {
                    return members[entry * MEMBER_STRIDE];
                }
            }
            return null;
        }

        /**
         * At most three quarters full, the hashes beside the entries keep longer probes cheap.
         */
        private static int capacity(int size)
        {
            return Integer.highestOneBit(Math.max(1, size + size / 3)) << 1;
        }

        static final class Entries
        {
            private final boolean byDescriptor;
            private final Map<String, Integer> ownerIndices = new HashMap<>();

            private int[] ownerOf = new int[16];
            private String[] members = new String[16 * MEMBER_STRIDE];
            private int size;

            Entries(boolean byDescriptor)
            {
                this.byDescriptor = byDescriptor;
            }

            void add(String owner, String name, @Nullable String desc, String to)
            {
                if (size == ownerOf.length)
                {
                    ownerOf = Arrays.copyOf(ownerOf, size * 2);
                    members = Arrays.copyOf(members, size * 2 * MEMBER_STRIDE);
                }
                Integer index = ownerIndices.get(owner);
                if (index == null)
                {
                    index = ownerIndices.size();
                    ownerIndices.put(owner, index);
                }
                ownerOf[size] = index;
                int base = size * MEMBER_STRIDE;
                members[base] = name;
                members[base + 1] = desc;
                members[base + 2] = to;
                size++;
            }

            /**
             * A later entry for the same member replaces the earlier one.
             */
            MemberTable build()
            {
                int ownerCount = ownerIndices.size();
                String[] owners = new String[ownerCount];
                ownerIndices.forEach((owner, index) -> owners[index] = owner);

                int[] counts = new int[ownerCount];
                for (int i = 0; i < size; i++)
                {
                    counts[ownerOf[i]]++;
                }
                // Gives each owner a run of slots sized to its member count
                int[] runStarts = new int[ownerCount];
                int slotCount = 0;
                int[] ownerSlots = new int[capacity(ownerCount) * OWNER_STRIDE];
                for (int i = 0; i < ownerCount; i++)
                {
                    int pairs = capacity(counts[i]) * 2;
                    int hash = mix(owners[i].hashCode());
                    int at = ~findOwner(owners, ownerSlots, hash, owners[i]);
                    ownerSlots[at] = hash;
                    ownerSlots[at + 1] = i + 1;
                    ownerSlots[at + 2] = slotCount;
                    // A mask over even offsets, where the pairs start
                    ownerSlots[at + 3] = pairs - 2;
                    runStarts[i] = slotCount;
                    slotCount += pairs;
                }

                MemberTable table = new MemberTable(byDescriptor, owners, ownerSlots, new String[size * MEMBER_STRIDE], new int[slotCount]);
                int entries = 0;
                for (int i = 0; i < size; i++)
                {
                    int start = runStarts[ownerOf[i]];
                    int mask = capacity(counts[ownerOf[i]]) * 2 - 2;
                    int from = i * MEMBER_STRIDE;
                    int hash = table.memberHash(members[from], members[from + 1]);
                    int found = table.findMember(start, mask, hash, members[from], members[from + 1]);
                    int to = found >= 0 ? found : entries;
                    System.arraycopy(members, from, table.members, to * MEMBER_STRIDE, MEMBER_STRIDE);
                    if (found < 0)
                    {
                        table.memberSlots[start + ~found] = hash;
                        table.memberSlots[start + ~found + 1] = ++entries;
                    }
                }
                if (entries == size)
                {
                    return table;
                }
                // Entries that replaced an earlier one left room at the end
                return new MemberTable(
                    byDescriptor, owners, ownerSlots, Arrays.copyOf(table.members, entries * MEMBER_STRIDE), table.memberSlots
                );
            }
        }
    }

}
