package zone.rong.mixinbooter.util;

import com.cleanroommc.cleanroom.util.CleanroomEnvironment;

/**
 * @deprecated use {@link CleanroomEnvironment}
 */
@Deprecated
public class Environment {

    public static String minecraftVersion() {
        return "1.12.2";
    }

    public static boolean inDev() {
        return CleanroomEnvironment.isDevelopment();
    }

    public static String side() {
        return CleanroomEnvironment.side().name();
    }

}
