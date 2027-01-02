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

package net.minecraftforge.fml.common.discovery;

import java.io.File;
import java.util.List;
import java.util.Set;

import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.discovery.ModSource;
import com.cleanroommc.cleanroom.util.HideFromUserdev;
import net.minecraftforge.fml.common.ModContainer;

/**
 * What old mods see of a {@link ModSource}.
 */
@HideFromUserdev(replacement = "com.cleanroommc.cleanroom.boot.bedrock.SourceScan")
public class ModCandidate
{
    private final File classPathRoot;
    private final ModSource source;
    private final ContainerType sourceType;
    private final boolean classpath;
    private final boolean isMinecraft;
    private ASMDataTable table;

    public ModCandidate(ModSource source)
    {
        this.classPathRoot = source.file();
        this.source = source;
        this.sourceType = source.file().isDirectory() ? ContainerType.DIR : ContainerType.JAR;
        this.isMinecraft = false;
        this.classpath = true;
    }

    public ModCandidate(File classPathRoot, File modContainer, ContainerType sourceType)
    {
        this(classPathRoot, modContainer, sourceType, false, false);
    }

    public ModCandidate(File classPathRoot, File resourcePathRoot)
    {
        this.classPathRoot = classPathRoot;
        this.source = new ModSource(classPathRoot, resourcePathRoot, this);
        this.sourceType = ContainerType.DIR;
        this.isMinecraft = false;
        this.classpath = true;
    }
    
    public ModCandidate(File classPathRoot, File modContainer, ContainerType sourceType, boolean isMinecraft, boolean classpath)
    {
        this.classPathRoot = classPathRoot;
        this.source = new ModSource(modContainer, classPathRoot, this);
        this.sourceType = sourceType;
        this.isMinecraft = isMinecraft;
        this.classpath = classpath;
    }

    public ModSource source()
    {
        return source;
    }

    public File getClassPathRoot()
    {
        return classPathRoot;
    }
    
    public File getResourcePathRoot()
    {
        return source.resources();
    }

    public File getModContainer()
    {
        return source.file();
    }

    public ContainerType getSourceType()
    {
        return sourceType;
    }
    
    public List<ModContainer> explore(ASMDataTable table)
    {
        this.table = table;
        SourceIndex index = SourceIndex.current();
        SourceScan scan = index == null ? null : index.source(getModContainer().toPath());
        if (scan != null)
        {
            return source.explore(scan, table);
        }
        source.mods(sourceType.findMods(this, table));
        return source.mods();
    }

    public void addClassEntry(String name)
    {
        String pkg = source.add(name.substring(0, name.lastIndexOf('.'))); // strip the .class
        if (pkg != null)
        {
            this.table.registerPackage(this,pkg);
        }
    }

    public boolean isClasspath()
    {
        return classpath;
    }
    
    public boolean isMinecraftJar()
    {
        return isMinecraft;
    }
    
    public Set<String> getClassList()
    {
        return source.classes();
    }
    
    public List<ModContainer> getContainedMods()
    {
        return source.mods();
    }
    
    public List<String> getContainedPackages()
    {
        return source.packages();
    }
}
