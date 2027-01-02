package zone.rong.mixinbooter.service;

import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanmix.CleanMixHooks;
import com.cleanroommc.cleanroom.mod.Mods;

import java.io.File;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * @deprecated use {@link Mods}
 */
@Deprecated
public final class ModDiscoverer {

    private ModDiscoverer() { }

    public static boolean isModPresent(String modId) {
        return Mods.isLoaded(modId);
    }

    public static String getModName(String modId) {
        ModDescriptor mod = Mods.get(modId);
        return mod == null ? null : mod.name();
    }

    public static String getModVersion(String modId) {
        ModDescriptor mod = Mods.get(modId);
        return mod == null || mod.version().isEmpty() ? null : mod.version();
    }

    public static boolean isModNamed(String modId, String name) {
        return name != null && name.equals(getModName(modId));
    }

    public static boolean isModVersionInRange(String modId, String range) {
        return range != null && Mods.isLoaded(modId, range);
    }

    public static Set<String> getPresentMods() {
        return Mods.ids();
    }

    public static Set<File> getModSources(String modId) {
        SourceScan scan = Mods.source(modId);
        return scan == null ? Set.of() : Set.of(scan.source().path().toFile());
    }

    public static String getModFromSource(File source) {
        Set<String> ids = getModsFromSource(source);
        return ids.isEmpty() ? null : ids.iterator().next();
    }

    public static Set<String> getModsFromSource(File source) {
        SourceIndex index = SourceIndex.current();
        SourceScan scan = index == null ? null : index.source(source.toPath());
        return scan == null
            ? Set.of()
            : index.mods().of(scan.source()).stream().map(ModDescriptor::id).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    public static void applyForceLoadAsMod() {
        // NO-OP
    }

    public static void rescueDroppedCoremods() {
        // NO-OP
    }

    public static void crash(String message) {
        CleanMixHooks.crash(message);
    }

    public static void flushCrashes() {
        CleanMixHooks.flushCrashes();
    }

}
