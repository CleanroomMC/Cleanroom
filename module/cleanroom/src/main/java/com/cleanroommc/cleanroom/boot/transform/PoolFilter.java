/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.transform;

import com.cleanroommc.cleanroom.boot.transform.internal.CompiledPoolFilter;
import com.cleanroommc.cleanroom.util.Logical;

import java.util.Objects;

/**
 * Matches constant-pool entries directly against class bytes. Immutable.
 * Attach one via {@link ClassTransformer#poolFilter()} or {@link ClassTransformer.Builder#requirePool(PoolFilter)}
 * to skip non-matching classes before decoding.
 */
public final class PoolFilter implements Logical<PoolFilter> {

    private static final PoolFilter ANY = new PoolFilter(CompiledPoolFilter.ANY);
    private static final PoolFilter NONE = new PoolFilter(CompiledPoolFilter.NONE);

    private final CompiledPoolFilter compiled;

    private PoolFilter(CompiledPoolFilter compiled) {
        this.compiled = compiled;
    }

    public static PoolFilter any() {
        return ANY;
    }

    public static PoolFilter none() {
        return NONE;
    }

    public static PoolFilter majorVersion(int major) {
        return new PoolFilter(CompiledPoolFilter.majorVersion(major));
    }

    public static PoolFilter containsUtf8(String value) {
        return new PoolFilter(CompiledPoolFilter.utf8(Objects.requireNonNull(value)));
    }

    public static PoolFilter containsAnyUtf8(String... values) {
        return new PoolFilter(CompiledPoolFilter.utf8Any(values));
    }

    public static PoolFilter containsAllUtf8(String... values) {
        return new PoolFilter(CompiledPoolFilter.utf8All(values));
    }

    public static PoolFilter containsStringLiteral(String value) {
        return new PoolFilter(CompiledPoolFilter.stringLiteral(Objects.requireNonNull(value)));
    }

    public static PoolFilter containsClass(String internalName) {
        return new PoolFilter(CompiledPoolFilter.classEntry(Objects.requireNonNull(internalName)));
    }

    public static PoolFilter containsMethodRef(String ownerInternalName, String methodName) {
        return new PoolFilter(CompiledPoolFilter.memberRef(ownerInternalName, methodName, "", true));
    }

    public static PoolFilter containsMethodRef(String ownerInternalName, String methodName, String descriptor) {
        return new PoolFilter(CompiledPoolFilter.memberRef(ownerInternalName, methodName, descriptor, true));
    }

    public static PoolFilter containsFieldRef(String ownerInternalName, String fieldName) {
        return new PoolFilter(CompiledPoolFilter.memberRef(ownerInternalName, fieldName, "", false));
    }

    public static PoolFilter containsFieldRef(String ownerInternalName, String fieldName, String descriptor) {
        return new PoolFilter(CompiledPoolFilter.memberRef(ownerInternalName, fieldName, descriptor, false));
    }

    public static PoolFilter containsPrefix(String prefix) {
        return new PoolFilter(CompiledPoolFilter.prefix(Objects.requireNonNull(prefix)));
    }

    public static PoolFilter containsSubstring(String substring) {
        return new PoolFilter(CompiledPoolFilter.substring(Objects.requireNonNull(substring)));
    }

    public static PoolFilter containsAnySubstring(String... substrings) {
        return new PoolFilter(CompiledPoolFilter.anySubstring(substrings));
    }

    public static PoolFilter allOf(PoolFilter... filters) {
        return Logical.allOf(ANY, filters);
    }

    public static PoolFilter anyOf(PoolFilter... filters) {
        return Logical.anyOf(NONE, filters);
    }

    public static PoolFilter ofCompiled(CompiledPoolFilter compiled) {
        if (compiled == CompiledPoolFilter.ANY) {
            return ANY;
        }
        if (compiled == CompiledPoolFilter.NONE) {
            return NONE;
        }
        return new PoolFilter(compiled);
    }

    @Override
    public PoolFilter and(PoolFilter other) {
        return ofCompiled(CompiledPoolFilter.and(this.compiled, other.compiled));
    }

    @Override
    public PoolFilter or(PoolFilter other) {
        return ofCompiled(CompiledPoolFilter.or(this.compiled, other.compiled));
    }

    @Override
    public PoolFilter not() {
        return ofCompiled(CompiledPoolFilter.not(this.compiled));
    }

    public boolean matches(byte[] classBytes) {
        return compiled.matches(classBytes, classBytes.length);
    }

    public boolean matches(byte[] classBytes, int length) {
        return compiled.matches(classBytes, length);
    }

    public CompiledPoolFilter unwrap() {
        return compiled;
    }

}
