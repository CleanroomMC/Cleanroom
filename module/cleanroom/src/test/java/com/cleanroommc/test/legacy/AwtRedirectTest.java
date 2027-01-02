/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.test.legacy;

import com.cleanroommc.cleanroom.compatibility.AwtHooks;
import com.cleanroommc.cleanroom.compatibility.JavaCompatibilityModule;
import com.cleanroommc.test.TestZips;

import org.junit.jupiter.api.Test;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.awt.Desktop;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.KeyEvent;
import java.io.File;
import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JFileChooser;
import javax.swing.JOptionPane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class AwtRedirectTest {

    @Test
    void redirectsEveryCallToAnExistingHook() throws IOException {
        byte[] bytes = TestZips.bytes(Caller.class);
        List<String[]> calls = new ArrayList<>();
        new ClassReader(JavaCompatibilityModule.transform("Caller", bytes)).accept(new ClassVisitor(Opcodes.ASM9) {

                    @Override
                    public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                        return new MethodVisitor(Opcodes.ASM9) {

                            @Override
                            public void visitMethodInsn(int opcode, String owner, String name, String desc,
                                    boolean itf) {
                                calls.add(new String[] { owner, name, desc });
                            }

                        };
                    }

                },
                0);
        assertThat(calls).noneMatch(call -> call[0].equals("javax/swing/JOptionPane")
                || call[0].equals("java/awt/Toolkit") && !call[1].equals("getDefaultToolkit")
                || call[0].equals("javax/swing/JFileChooser") && !call[1].equals("<init>")
                || call[0].equals("java/awt/Desktop"));
        List<String[]> hooks = calls.stream().filter(call -> call[0].endsWith("AwtHooks")).toList();
        assertThat(hooks).hasSize(21);
        for (String[] hook : hooks) {
            assertThatCode(() -> MethodHandles.publicLookup()
                    .findStatic(AwtHooks.class, hook[1], MethodType.fromMethodDescriptorString(hook[2], null)))
                    .as(hook[1] + hook[2])
                    .doesNotThrowAnyException();
        }
        assertThat(AwtHooks.getDesktop()).isNotNull();
        assertThat(AwtHooks.getSystemClipboard(null)).isNotNull();
    }

    @SuppressWarnings("unused")
    static final class Caller {

        void calls() throws Exception {
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(""), null);
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(new URI("https://example.com"));
            }
            Desktop.getDesktop().open(new File("."));
            Desktop.getDesktop().mail();
            JOptionPane.showMessageDialog(null, "message");
            JOptionPane.showMessageDialog(null, "message", "title", JOptionPane.ERROR_MESSAGE);
            JOptionPane.showConfirmDialog(null, "message", "title", JOptionPane.YES_NO_OPTION);
            JOptionPane.showOptionDialog(null, "message", "title", 0, 0, null, new Object[] { "a" }, "a");
            Toolkit toolkit = Toolkit.getDefaultToolkit();
            toolkit.getScreenSize();
            toolkit.getScreenInsets(null);
            toolkit.getScreenResolution();
            toolkit.getLockingKeyState(KeyEvent.VK_CAPS_LOCK);
            JFileChooser chooser = new JFileChooser();
            chooser.showOpenDialog(null);
            chooser.showSaveDialog(null);
            chooser.showDialog(null, "Pick");
        }

    }

}
