/*
 * Copyright (c) 2023 LemonCaramel
 *
 * This file is licensed under the MIT License.
 * See the LICENSE file in the root of the Mica module for the full license text.
 */

package com.cleanroommc.cleanroom.client.windows;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.ptr.IntByReference;

public interface NtDll extends Library {

    /* NTDLL */
    NtDll INSTANCE = Native.load("ntdll", NtDll.class);

    void RtlGetNtVersionNumbers(
            IntByReference MajorVersion,
            IntByReference MinorVersion,
            IntByReference BuildNumber
    );

    static void initializeWindowsInformation(long handle) {
        // Get Windows Info
        final IntByReference majorVersion = new IntByReference();
        final IntByReference buildNumber = new IntByReference();
        INSTANCE.RtlGetNtVersionNumbers(majorVersion, new IntByReference(), buildNumber);

        // Write Info
        WindowsProperties.majorVersion = majorVersion.getValue();
        WindowsProperties.buildNumber = (buildNumber.getValue() & ~0xF0000000);
        WindowsProperties.handle = handle;
    }

}
