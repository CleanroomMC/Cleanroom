/*
 * Minecraft Forge
 * Copyright (c) 2016-2020.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation version 2.1
 * of the License.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301  USA
 */

package net.minecraftforge.fml.common;

import com.cleanroommc.cleanroom.util.HideFromUserdev;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares an API id that is checked and sorted like a mod, and never loads.
 *
 * @deprecated ship the API as a mod with a {@code mod.json} of {@code "kind": "api"}
 */
@Deprecated
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PACKAGE)
@HideFromUserdev(replacement = "mod.json and com.cleanroommc.cleanroom.mod.Mod")
public @interface API {
    String owner();
    String provides();
    String apiVersion();
}
