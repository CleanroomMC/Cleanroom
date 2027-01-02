/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.util;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Digests every JDK has, without the checked exception {@link MessageDigest#getInstance(String)} declares.
 */
public final class Digests {

    private Digests() { }

    /**
     * A new SHA-256 digest, for one thread.
     */
    public static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

}
