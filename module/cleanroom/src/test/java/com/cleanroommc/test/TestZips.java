/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

public final class TestZips {

    private TestZips() { }

    public static byte[] zip(Map<String, byte[]> entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(entry.getKey()));
                out.write(entry.getValue());
            }
        }
        return bytes.toByteArray();
    }

    /**
     * @return where a jar holds the class
     */
    public static String entry(Class<?> type) {
        return type.getName().replace('.', '/') + ".class";
    }

    /**
     * @return the class file a loaded class came from
     */
    public static byte[] bytes(Class<?> type) throws IOException {
        try (InputStream in = type.getResourceAsStream('/' + entry(type))) {
            return Objects.requireNonNull(in, type.getName()).readAllBytes();
        }
    }

    /**
     * Signs a jar with a key of its own, left beside it.
     */
    public static void sign(Path jar) throws IOException, InterruptedException {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path store = jar.resolveSibling("signing.p12");
        run(bin.resolve("keytool").toString(), "-genkeypair", "-keystore", store.toString(), "-storetype", "PKCS12",
                "-storepass", "password", "-alias", "test", "-keyalg", "EC", "-dname", "CN=Test", "-validity", "1");
        run(bin.resolve("jarsigner").toString(), "-keystore", store.toString(), "-storetype", "PKCS12", "-storepass",
                "password", jar.toString(), "test");
    }

    private static void run(String... command) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(process.waitFor()).as(output).isZero();
    }

}
