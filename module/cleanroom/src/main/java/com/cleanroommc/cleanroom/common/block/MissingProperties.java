/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.common.block;

import com.cleanroommc.cleanroom.config.FixesConfig;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import org.jspecify.annotations.Nullable;

import net.minecraft.block.properties.IProperty;
import net.minecraft.block.state.BlockStateBase;
import net.minecraft.block.state.IBlockState;

import java.io.IOException;
import java.io.InputStream;
import java.lang.StackWalker.StackFrame;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.MethodModel;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Answers for a property that a state's block doesn't have, where vanilla always threw.
 * <p>
 * Mods read a property from whatever block is at a position, which may have turned into air or another block.
 * Such a call now goes on with a stand-in value and one warning for each caller.
 * Mods also catch the exception to find out whether a block has the property, so a caller that may catch it still gets it.
 * {@link FixesConfig.Vanilla#missingBlockProperties} brings back vanilla's exception for every caller.
 */
public final class MissingProperties {

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);
    private static final Set<String> CAUGHT = Set.of("java/lang/IllegalArgumentException", "java/lang/RuntimeException",
            "java/lang/Exception", "java/lang/Throwable");
    private static final ObjSet<String> REPORTED = ObjSet.concurrent();
    /**
     * Whether each of a class's methods has a handler for the exception, by name and descriptor
     */
    private static final ClassValue<Map<String, Boolean>> CATCHES = new ClassValue<>() {

        @Override
        protected Map<String, Boolean> computeValue(Class<?> type) {
            Map<String, Boolean> catches = new HashMap<>();
            try (InputStream in = type.getResourceAsStream(type.getName().substring(type.getName().lastIndexOf('.') + 1)
                            + ".class")) {
                if (in != null) {
                    for (MethodModel method : ClassFile.of().parse(in.readAllBytes()).methods()) {
                        catches.put(method.methodName().stringValue() + method.methodType().stringValue(),
                                catches(method));
                    }
                }
            } catch (IOException | IllegalArgumentException e) {
                catches.clear();
            }
            return catches;
        }

    };

    private MissingProperties() { }

    /**
     * Stands in for the value of a property that {@code state} doesn't have.
     *
     * @return false for a boolean property, otherwise the property's first value
     * @throws IllegalArgumentException when the caller may catch it, or the fix is off
     */
    public static Comparable<?> value(IBlockState state, IProperty<?> property) {
        check(state, property, "get");
        return property.getValueClass() == Boolean.class ? false : property.getAllowedValues().iterator().next();
    }

    /**
     * Stands in for setting a property that {@code state} doesn't have, which leaves the state as it is.
     *
     * @throws IllegalArgumentException when the caller may catch it, or the fix is off
     */
    public static IBlockState unchanged(IBlockState state, IProperty<?> property) {
        check(state, property, "set");
        return state;
    }

    private static void check(IBlockState state, IProperty<?> property, String action) {
        StackFrame caller = WALKER.walk(frames -> frames.filter(frame -> !isState(frame.getDeclaringClass()))
                .findFirst()
                .orElse(null));
        boolean strict = !FixesConfig.VANILLA.missingBlockProperties || mayCatch(caller);
        if (strict || REPORTED.add(caller.getClassName() + '.' + caller.getMethodName() + ' ' + property.getName())) {
            IllegalArgumentException exception = new IllegalArgumentException("Cannot " + action + " property "
                            + property + " as it does not exist in " + state.getBlock().getBlockState());
            if (strict) {
                throw exception;
            }
            CleanroomLog.compatibility()
                    .warn("{}.{} expected another block, and would have crashed without Cleanroom",
                            caller.getClassName(), caller.getMethodName(), exception);
        }
    }

    private static boolean isState(Class<?> type) {
        return type == MissingProperties.class
                || BlockStateBase.class.isAssignableFrom(type) && type.getName().startsWith("net.minecraft");
    }

    /**
     * Goes by the whole method, as mixins and transformers move the offsets in the class's own file.
     * Vanilla's files aren't readable under their runtime names, and only its command block packets catch the exception.
     */
    private static boolean mayCatch(@Nullable StackFrame caller) {
        if (caller == null) {
            return true;
        }
        if (caller.getClassName().startsWith("net.minecraft.")) {
            return caller.getClassName().equals("net.minecraft.network.NetHandlerPlayServer");
        }
        return CATCHES.get(caller.getDeclaringClass())
                .getOrDefault(caller.getMethodName() + caller.getDescriptor(), true);
    }

    private static boolean catches(MethodModel method) {
        return method.findAttribute(Attributes.code())
                .stream()
                .flatMap(code -> code.exceptionHandlers().stream())
                .anyMatch(handler -> handler.catchType()
                        .filter(type -> CAUGHT.contains(type.asInternalName()))
                        .isPresent());
    }

}
