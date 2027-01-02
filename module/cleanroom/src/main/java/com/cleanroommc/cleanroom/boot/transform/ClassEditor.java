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

import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Primary transformation surface passed to {@link ClassTransformer#transform(ClassTarget, ClassEditor)} and
 * {@link TransformPlan#build(Consumer)}.
 * <p>
 * May be used either with chained fluent calls or as a clean imperative handle inside a class implementation.
 * The runtime reuses a thread-local {@link ClassEditor} across invocations to avoid allocation on hot paths.
 */
public interface ClassEditor {

    /**
     * Returns a lazy raw-byte view of the current class bytes. Only call when your transform actually needs to inspect
     * class metadata, since pure declarative edits fuse more aggressively without reading the view.
     */
    ClassView view();

    // --- Class header ---
    ClassEditor addFlags(int flags);

    ClassEditor removeFlags(int flags);

    default ClassEditor makePublic() {
        return removeFlags(Access.PRIVATE | Access.PROTECTED).addFlags(Access.PUBLIC);
    }

    ClassEditor superclass(String internalName);

    ClassEditor addInterface(String internalName);

    ClassEditor removeInterface(String internalName);

    /**
     * Replaces {@code oldInternalName} with {@code newInternalName}. Fails if {@code oldInternalName} is not declared.
     */
    ClassEditor replaceInterface(String oldInternalName, String newInternalName);

    ClassEditor annotations(Consumer<AnnotationEditor> edit);

    // --- Whole-class recomputation / remapping ---
    ClassEditor recomputeMaxs();

    ClassEditor recomputeFrames();

    /**
     * The caller guarantees that edits preserve existing stack map frames and stack and local limits.
     * Added methods must be straight-line code. Their limits are computed automatically.
     * Explicit recomputation requests still take precedence.
     */
    default ClassEditor preserveFrames() {
        return this;
    }

    ClassEditor remap(Consumer<RemapEditor> edit);

    // --- Fields ---
    FieldEditor field(String name);

    FieldEditor field(String name, String descriptor);

    FieldEditor fields(Predicate<MemberView.FieldView> predicate);

    /**
     * Adds a field strictly. Fails if a field with the exact same name and descriptor already exists.
     */
    ClassEditor addField(String name, String descriptor, int flags);

    /**
     * Adds a field only if no field with the exact same name and descriptor exists; skips (and logs at debug)
     * otherwise.
     */
    ClassEditor addFieldIfAbsent(String name, String descriptor, int flags);

    /**
     * Strictly replaces an existing field with the same name and descriptor. Fails if absent.
     */
    ClassEditor replaceField(String name, String descriptor, int flags);

    /**
     * Strictly replaces an existing field {@code name:oldDescriptor} with {@code name:newDescriptor} and {@code flags}.
     * Fails if {@code name:oldDescriptor} is absent.
     */
    ClassEditor replaceField(String name, String oldDescriptor, String newDescriptor, int flags);

    /**
     * Upserts a field: replaces {@code name:descriptor} if present, otherwise adds it.
     */
    ClassEditor putField(String name, String descriptor, int flags);

    ClassEditor removeField(String name);

    ClassEditor removeField(String name, String descriptor);

    ClassEditor removeFields(Predicate<MemberView.FieldView> predicate);

    // --- Methods ---
    MethodEditor method(String name, String descriptor);

    MethodEditor methodsNamed(String... names);

    MethodEditor constructor(String descriptor);

    MethodEditor constructors();

    MethodEditor staticInitializer();

    MethodEditor methods(Predicate<MemberView.MethodView> predicate);

    MethodEditor allMethods();

    /**
     * Adds a method with the given body. Fails if a method with the exact same name and descriptor already exists.
     */
    ClassEditor addMethod(String name, String descriptor, int flags, Consumer<CodeEmitter> body);

    /**
     * Adds a method with optional annotations (runs {@code annotations} on the newly emitted method).
     */
    ClassEditor addMethod(String name, String descriptor, int flags, Consumer<AnnotationEditor> annotations,
            Consumer<CodeEmitter> body);

    /**
     * Adds a method only if no method with the exact same name and descriptor exists on the class.
     */
    ClassEditor addMethodIfAbsent(String name, String descriptor, int flags, Consumer<CodeEmitter> body);

    /**
     * Adds a method only if no overload with the given name exists on the class.
     */
    ClassEditor addMethodIfNameAbsent(String name, String descriptor, int flags, Consumer<CodeEmitter> body);

    /**
     * Adds a method only when {@code capture} is non-empty (e.g. lifted via {@link MethodEditor.BetweenBuilder#liftTo}).
     */
    ClassEditor addMethodIfCaptured(CodeCapture capture, String name, String descriptor, int flags,
            Consumer<CodeEmitter> body);

    /**
     * Strictly replaces an existing method with the exact same name and descriptor. Fails if absent.
     */
    ClassEditor replaceMethod(String name, String descriptor, int flags, Consumer<CodeEmitter> body);

    ClassEditor replaceMethod(String name, String descriptor, int flags, Consumer<AnnotationEditor> annotations,
            Consumer<CodeEmitter> body);

    /**
     * Upserts a method: replaces {@code name + descriptor} if present, otherwise adds it.
     */
    ClassEditor putMethod(String name, String descriptor, int flags, Consumer<CodeEmitter> body);

    ClassEditor putMethod(String name, String descriptor, int flags, Consumer<AnnotationEditor> annotations,
            Consumer<CodeEmitter> body);

    ClassEditor removeMethod(String name, String descriptor);

    ClassEditor removeMethods(Predicate<MemberView.MethodView> predicate);

    default ClassEditor addNoArgConstructor(int flags, String superInternalName) {
        return addMethodIfAbsent(Descriptor.INIT, Descriptor.VOID_METHOD, flags,
                code -> code.loadThis().invokeConstructor(superInternalName, Descriptor.VOID_METHOD).returnVoid());
    }

}
