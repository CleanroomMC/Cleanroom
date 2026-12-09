/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.crash;

import com.cleanroommc.cleanroom.util.RelativelyOrdered;

import org.jspecify.annotations.Nullable;

/**
 * Recognizes a crash and explains it, or turns it into problems the player can fix.
 * <p>
 * A digester is a service, named in {@code META-INF/services/com.cleanroommc.cleanroom.boot.crash.CrashDigestService}.
 * Boot loads digesters before any mod class loads, and they digest every crash after they're registered.
 * <p>
 * A digester's package loads on the scan loader, which sees only the boot libraries, while the rest of its mod loads
 * on the game loader. So it keeps to a package of its own, and reads game classes by name.
 */
public interface CrashDigestService extends RelativelyOrdered {

    /**
     * @return what the crash means, or null when this digester doesn't recognize it
     */
    @Nullable
    CrashDigest digest(Crash crash);

}
