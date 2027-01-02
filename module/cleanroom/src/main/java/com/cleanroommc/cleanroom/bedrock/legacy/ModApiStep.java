/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.bedrock.legacy;

import com.cleanroommc.cleanroom.boot.bedrock.Facets;
import com.cleanroommc.cleanroom.boot.transform.ByteTransformer;
import com.cleanroommc.cleanroom.boot.transform.ClassTarget;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import net.minecraftforge.fml.common.asm.transformers.ModAPITransformer;
import net.minecraftforge.fml.common.discovery.ASMDataTable;

import java.util.List;

/**
 * {@code forge:mod_api}, Forge's {@code @Optional} stripping for only the classes the annotation index lists.
 * Mods with a {@code mod.json} don't get it. Older Cleanroom mods do, because released ones rely on it.
 */
public final class ModApiStep implements ByteTransformer {

    private static final List<String> OPTIONALS = List.of("net.minecraftforge.fml.common.Optional$InterfaceList",
            "net.minecraftforge.fml.common.Optional$Interface", "net.minecraftforge.fml.common.Optional$Method");

    private final ModAPITransformer transformer;
    /**
     * Internal names
     */
    private final ObjSet<String> classes = ObjSet.create();

    public ModApiStep(ModAPITransformer transformer, ASMDataTable table) {
        this.transformer = transformer;
        OPTIONALS.forEach(optional -> table.getAll(optional)
                .forEach(data -> classes.add(data.getClassName().replace('.', '/'))));
    }

    @Override
    public String id() {
        return "forge:mod_api";
    }

    @Override
    public boolean handles(ClassTarget target) {
        if (classes.isEmpty() || target.source() != null && target.source().facet(Facets.MOD) != null) {
            return false;
        }
        String name = target.name();
        return classes.contains(name.endsWith("$class") ? name.substring(0, name.length() - "$class".length()) : name);
    }

    @Override
    public byte[] transform(String className, byte[] bytes) {
        return transformer.transform(className.replace('/', '.'), null, bytes);
    }

}
