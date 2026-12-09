/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.bedrock;

import com.cleanroommc.cleanroom.cache.Instance;
import com.cleanroommc.cleanroom.util.RelativelyOrdered;

import java.io.IOException;
import java.lang.classfile.ClassModel;
import java.util.Set;

/**
 * Recognises content in a source and attaches facets for it, during the scan and before any class loads.
 * <p>
 * A reader is a scan service, named in
 * {@code META-INF/services/com.cleanroommc.cleanroom.boot.bedrock.SourceDigestService}.
 * It reads many sources at once, so it keeps no state of its own. Readers are ordered by {@link #before()} and
 * {@link #after()}, and each sees the facets earlier readers attached.
 */
public interface SourceDigestService extends RelativelyOrdered {

    /**
     * @throws IOException like any other failure, drops what this reader attached to the source and nothing else. It is
     *     logged, and the reader sees the source again on the next launch
     */
    void read(Content content) throws IOException;

    /**
     * UTF-8 constant pool strings, such as an annotation's descriptor. Each class whose pool names one goes to
     * {@link #readClass}, parsed once for every reader that asked.
     */
    default Set<String> classStrings() {
        return Set.of();
    }

    /**
     * As {@link #classStrings}, for strings a UTF-8 entry holds anywhere, such as a package inside a descriptor.
     */
    default Set<String> classSubstrings() {
        return Set.of();
    }

    /**
     * Runs before {@link #read}, on the source's scan thread, once per selected class. {@link ClassReader#readBytes}
     * on the model's constant pool gives the class's bytes. A reader that collects across
     * classes attaches a collection on the first call and adds to it after.
     */
    default void readClass(ClassModel model, Content content) throws IOException { }

    /**
     * Part of the persisted index's signature. Raise it when what the reader attaches changes, so every source is read again.
     * A changed jar has the same effect for a reader a mod provides.
     */
    default int version() {
        return 0;
    }

    /**
     * {@link Instance} inputs what the reader attaches depends on, such as {@link Instance#CONFIGS}. Every source
     * is read again when one of their digests changes.
     */
    default Set<String> instance() {
        return Set.of();
    }

    /**
     * What the code index must record for this reader, on top of what {@code cleanroom.bedrock.index} asks for.
     */
    default Set<IndexPart> parts() {
        return Set.of();
    }

}
