/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.language;

import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.scala.ScalaRuntimes;
import com.cleanroommc.cleanroom.boot.transform.ExcludeFromTransformation;
import com.cleanroommc.cleanroom.language.scala.ScalaAdapter;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.HideFromUserdev;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;

import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.ILanguageAdapter;

@ExcludeFromTransformation
@HideFromUserdev
public final class LanguageAdapterRegistry {

    private static final ILanguageAdapter JAVA_ADAPTER = new ILanguageAdapter.JavaAdapter();
    private static final Obj2ObjMap<String, ILanguageAdapter> adapterRegistry = Obj2ObjMap.create();

    static {
        registerLanguageAdapter("java", JAVA_ADAPTER);
        SourceIndex index = SourceIndex.current();
        if (index != null && index.mods().isLoaded(ScalaRuntimes.MOD_ID)) {
            registerLanguageAdapter("scala", new ScalaAdapter());
        }
    }

    private LanguageAdapterRegistry() { }

    public static void registerLanguageAdapter(String language, ILanguageAdapter languageAdapter) {
        if (adapterRegistry.containsKey(language)) {
            CleanroomLog.mods()
                    .error("Language adapter {} of language {} already exists!",
                            adapterRegistry.get(language).getClass().getName(), language);
        } else {
            adapterRegistry.put(language, languageAdapter);
            CleanroomLog.mods()
                    .debug("Registering language adapter {} for language {}.", languageAdapter.getClass().getName(),
                            language);
        }
    }

    /**
     * @param language what a mod's {@code modLanguage} says, null when it says nothing
     * @return Java's adapter when nothing is registered for {@code language}
     */
    public static ILanguageAdapter getAdapterFor(@Nullable String language) {
        return language == null ? JAVA_ADAPTER : adapterRegistry.getOrDefault(language, JAVA_ADAPTER);
    }

}
