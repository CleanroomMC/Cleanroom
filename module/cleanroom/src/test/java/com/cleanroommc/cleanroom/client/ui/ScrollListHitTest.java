/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.ui;

import com.cleanroommc.lwjgly.LWJGLY;
import com.cleanroommc.lwjgly.spi.WindowBridge;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class ScrollListHitTest {

    private static final int LEFT = 10;
    private static final int TOP = 50;
    private static final int WIDTH = 100;
    private static final int HEIGHT = 104;
    private static final int ROW = 20;

    private final List<Integer> pressed = new ArrayList<>();
    private final List<Integer> clicked = new ArrayList<>();

    private boolean buttonDown;

    @BeforeEach
    void installMouse() {
        LWJGLY.setWindowBridge((WindowBridge) Proxy.newProxyInstance(WindowBridge.class.getClassLoader(),
                        new Class<?>[] { WindowBridge.class }, (_, method, _) -> switch (method.getName()) {
                            case "mouseButtonDown" -> this.buttonDown;
                            default -> throw new AssertionError(method);
                        }));
    }

    @AfterEach
    void removeMouse() {
        LWJGLY.setWindowBridge(null);
    }

    @Test
    void everyPointHitsTheRowDrawnThere() {
        TestList list = this.list(20, true);
        list.setPadding(8, 4, 6);
        list.setScrollBar(6, 12);
        for (float scroll : new float[] { 0.0F, 7.0F, 13.6F, 145.0F, 10_000.0F }) {
            list.setAmountScrolled(scroll);
            for (int y = TOP - 5; y < TOP + HEIGHT + 5; y++) {
                int expected = -1;
                for (int slot = 0; slot < 20; slot++) {
                    int top = list.getRowTop(slot);
                    if (y >= TOP && y < TOP + HEIGHT && y >= top && y < top + ROW) {
                        expected = slot;
                    }
                }
                assertThat(list.slotAt(LEFT + 30, y)).as("scroll %s, y %s", scroll, y).isEqualTo(expected);
            }
        }
    }

    @Test
    void oneClickFiresOnce() {
        TestList list = this.list(20, false);
        list.setPadding(8, 4, 0);
        list.setAmountScrolled(33.0F);
        int slot = list.slotAt(LEFT + 20, TOP + 40);

        this.click(list, LEFT + 20, TOP + 40);

        assertThat(this.pressed).containsExactly(slot);
        assertThat(this.clicked).containsExactly(slot);

        this.click(list, LEFT + 20, TOP + 40);
        assertThat(this.pressed).containsExactly(slot, slot);
        assertThat(this.clicked).containsExactly(slot, slot);
    }

    @Test
    void aButtonHeldSinceTheListAppearedClicksNothing() {
        TestList list = this.list(20, false);
        this.buttonDown = true;
        list.moveMouse(LEFT + 20, TOP + 40);
        list.moveMouse(LEFT + 20, TOP + 41);

        assertThat(this.clicked).isEmpty();
    }

    private TestList list(int rows, boolean handled) {
        TestList list = new TestList();
        list.replaceEntries(IntStream.range(0, rows).mapToObj(_ -> new ScrollList.Entry() {

                    @Override
                    public void drawEntry(int slot, int left, int top, int rowWidth, int rowHeight, int mouseX,
                            int mouseY, boolean hovered, float partialTicks) { }

                    @Override
                    public boolean mousePressed(int slot, int mouseX, int mouseY, int button, int relativeX,
                            int relativeY) {
                        assertThat(relativeX).isEqualTo(mouseX - list.getListLeft());
                        assertThat(relativeY).isEqualTo(mouseY - list.getRowTop(slot));
                        ScrollListHitTest.this.pressed.add(slot);
                        return handled;
                    }

                }).toList());
        return list;
    }

    /**
     * What a screen does with one click, which is a call for the event and then one for every later mouse event.
     */
    private void click(TestList list, int x, int y) {
        list.moveMouse(x, y);
        this.buttonDown = true;
        list.mouseClicked(x, y, 0);
        list.handleMouseInput();
        list.handleMouseInput();
        this.buttonDown = false;
        list.mouseReleased(x, y, 0);
        list.handleMouseInput();
    }

    private final class TestList extends ScrollList<ScrollList.Entry> {

        TestList() {
            super(null, LEFT, TOP, WIDTH, HEIGHT, ROW);
        }

        @Override
        protected void elementClicked(int slot, boolean doubleClick, int mouseX, int mouseY) {
            ScrollListHitTest.this.clicked.add(slot);
        }

        void moveMouse(int x, int y) {
            this.mouseX = x;
            this.mouseY = y;
            this.handleMouseInput();
        }

    }

}
