/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.discovery;

import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;

import com.google.common.collect.ForwardingMap;
import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.discovery.ASMDataTable.ASMData;
import net.minecraftforge.fml.common.discovery.asm.ModAnnotation;

import java.util.Map;

/**
 * The annotation values of an {@link ASMData} that came from the code index. It also carries the data's source, so Forge's
 * form of the values and the {@code ModCandidate} are only built when a mod asks.
 */
public final class IndexedValues extends ForwardingMap<String, Object> {

    private final ModSource source;
    private final ClassInfo.@Nullable Annotation annotation;

    private @Nullable Map<String, Object> values;

    /**
     * @param annotation null for an interface
     */
    IndexedValues(ModSource source, ClassInfo.@Nullable Annotation annotation) {
        this.source = source;
        this.annotation = annotation;
    }

    /**
     * A string element, or the name of an enum element's constant.
     */
    public static @Nullable String text(ASMData data, String element) {
        Map<String, Object> info = data.getAnnotationInfo();
        if (info instanceof IndexedValues indexed && indexed.annotation != null) {
            ClassInfo.Annotation annotation = indexed.annotation;
            return annotation.values().get(element) instanceof String text ? text : annotation.constant(element);
        }
        Object value = info.get(element);
        return value instanceof ModAnnotation.EnumHolder holder ? holder.getValue() : (String) value;
    }

    /**
     * The source of an annotation's data.
     */
    public static ModSource source(ASMData data) {
        return data.getAnnotationInfo() instanceof IndexedValues indexed
                ? indexed.source
                : data.getCandidate().source();
    }

    public ModSource source() {
        return source;
    }

    /**
     * Whether there are values, which an interface has none of.
     */
    public boolean present() {
        return annotation != null || values != null;
    }

    /**
     * Other values from the same source.
     */
    public IndexedValues with(@Nullable Map<String, Object> other) {
        IndexedValues copy = new IndexedValues(source, null);
        copy.values = other;
        return copy;
    }

    @Override
    protected synchronized Map<String, Object> delegate() {
        if (values == null) {
            values = ForgeAnnotations.values(annotation);
        }
        return values;
    }

}
