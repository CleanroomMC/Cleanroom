package net.minecraft.launchwrapper;

import com.cleanroommc.cleanroom.util.Blackboard;
import com.cleanroommc.cleanroom.util.HideFromUserdev;

import java.io.File;
import java.util.Map;

/**
 * LaunchWrapper's globals, which mods still read. Cleanroom's boot fills them.
 */
@HideFromUserdev(replacement = "com.cleanroommc.cleanroom.util.CleanroomEnvironment")
public class Launch {

    public static File minecraftHome;
    public static File assetsDir;
    public static volatile Map<String, Object> blackboard = Blackboard.legacyView();
    public static LaunchClassLoader classLoader;

    public static final ClassLoader appClassLoader = ClassLoader.getSystemClassLoader();

}
