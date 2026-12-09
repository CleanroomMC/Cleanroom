/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.security.CodeSigner;
import java.security.CodeSource;

/**
 * A {@link URLClassLoader} that gives the classes it defines {@link JavaCompatibilityModule}'s fixes, for mods that
 * load libraries through a loader of their own.
 */
public class CompatibleURLClassLoader extends URLClassLoader {

    static {
        ClassLoader.registerAsParallelCapable();
    }

    public CompatibleURLClassLoader(URL[] urls, ClassLoader parent) {
        super(urls, parent);
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        URL url = findResource(name.replace('.', '/').concat(".class"));
        if (url == null) {
            throw new ClassNotFoundException(name);
        }
        byte[] bytes;
        URL source;
        try {
            URLConnection connection = url.openConnection();
            source = connection instanceof JarURLConnection jar ? jar.getJarFileURL() : url;
            try (InputStream in = connection.getInputStream()) {
                bytes = in.readAllBytes();
            }
        } catch (IOException e) {
            throw new ClassNotFoundException(name, e);
        }
        bytes = JavaCompatibilityModule.transform(name, bytes, this);
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            String pkg = name.substring(0, dot);
            if (getDefinedPackage(pkg) == null) {
                try {
                    definePackage(pkg, null, null, null, null, null, null, null);
                } catch (IllegalArgumentException e) {
                    // Another thread defined it first
                }
            }
        }
        return defineClass(name, bytes, 0, bytes.length, new CodeSource(source, (CodeSigner[]) null));
    }

}
