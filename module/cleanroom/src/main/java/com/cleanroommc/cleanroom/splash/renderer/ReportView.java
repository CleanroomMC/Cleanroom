/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.splash.renderer;

import com.cleanroommc.vectra.api.list.floats.FloatList;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The problems that stop the launch, or a crash, in a scrolling panel with buttons below, in
 * layout units. The main thread feeds it the pointer in the same units, and the renderer may draw on a thread of its
 * own, so every method locks.
 */
public final class ReportView {

    private static final float MARGIN = 32;
    // The baseline and the middle of a capital below the top of a line, per unit of size
    private static final float BASELINE = 0.61F;
    private static final float CAP_MIDDLE = 0.32F;
    private static final float TITLE_Y = 16;
    private static final float TITLE_SIZE = 32;
    private static final float SUMMARY_SIZE = 15;
    private static final float SUMMARY_GAP = 24;
    private static final float PANEL_Y = 54;
    private static final float PANEL_HEIGHT = 242;
    private static final float PANEL_RADIUS = 8;
    private static final float PADDING = 12;
    private static final float TEXT_SIZE = 14;
    private static final float LINE_HEIGHT = 18;
    private static final float PROBLEM_GAP = 8;
    private static final float INDENT = 14;
    private static final float DOT = 6;
    private static final float SCROLL_STEP = LINE_HEIGHT * 2;
    private static final float SCROLLBAR_WIDTH = 3;
    private static final float BUTTON_Y = 312;
    private static final float BUTTON_HEIGHT = 28;
    private static final float BUTTON_PADDING = 14;
    private static final float BUTTON_GAP = 10;
    private static final float BUTTON_SIZE = 15;
    private static final long COPIED_NANOS = 1_500_000_000L;
    // A crash report section's title line, such as "== Reason =="
    private static final String HEADING = "== ";
    private static final String COLUMN_SPACES = " {2,}";
    private static final float COLUMN_GAP = 16;

    private final String title;
    private final String summary;
    private final List<String> items;
    private final boolean bullets;
    private final Action[] buttons;
    private final float[] buttonX;
    private final float[] buttonWidth;

    private @Nullable Object wrappedFont;
    private List<Line> lines = List.of();
    private float contentHeight;
    private String shownSummary = "";
    private float scroll;
    private float overflow;
    private float thumbY;
    private float thumbHeight;
    // Where the pointer holds the scrollbar's thumb, or -1
    private float grab = -1;
    private float pointerX = -1;
    private float pointerY = -1;
    private int pressed = -1;
    private @Nullable Action action;
    private long copiedUntil = System.nanoTime();

    private ReportView(String title, String summary, List<String> items, boolean bullets, Action... buttons) {
        this.title = title;
        this.summary = summary;
        this.items = items;
        this.bullets = bullets;
        this.buttons = buttons;
        buttonX = new float[buttons.length];
        buttonWidth = new float[buttons.length];
    }

    /**
     * @param restartable whether boot can run again, which it can't once the game loader exists
     */
    public static ReportView problems(List<String> problems, boolean restartable) {
        String summary = problems.size() == 1 ? "1 problem present" : problems.size() + " problems present";
        return restartable
                ? new ReportView("Cleanroom could not start", summary, List.copyOf(problems), true, Action.OPEN_MODS,
                        Action.COPY, Action.QUIT, Action.RESTART)
                : new ReportView("Cleanroom could not start", summary, List.copyOf(problems), true, Action.OPEN_MODS,
                        Action.COPY, Action.QUIT);
    }

    /**
     * Opens on the report's first section, the reason, past the header the file keeps for sites that read reports.
     *
     * @param description what the game was doing
     * @param saved       whether the report is in a file the player can open
     */
    public static ReportView crash(String description, String report, boolean saved) {
        // The fonts draw neither tabs nor carriage returns
        String all = report.replace("\r", "").replace("\t", "    ");
        int first = all.indexOf("\n" + HEADING);
        List<String> text = first < 0
                ? List.of(all)
                : Arrays.stream(all.substring(first + 1).split("\n(?=" + HEADING + ")")).map(String::strip).toList();
        return saved
                ? new ReportView("Minecraft has crashed!", description, text, false, Action.OPEN_REPORT, Action.COPY,
                        Action.QUIT)
                : new ReportView("Minecraft has crashed!", description, text, false, Action.COPY, Action.QUIT);
    }

    private static List<String> wrap(GlSplashRenderer<?, ?> canvas, String text, float width) {
        List<String> lines = new ArrayList<>();
        String line = "";
        for (String word : text.split(" ")) {
            String joined = line.isEmpty() ? word : line + " " + word;
            if (canvas.width(joined, TEXT_SIZE) <= width) {
                line = joined;
                continue;
            }
            if (!line.isEmpty()) {
                lines.add(line);
            }
            // A path longer than a line breaks after a separator where it can
            while (canvas.width(word, TEXT_SIZE) > width) {
                int fit = fit(canvas, word, width, TEXT_SIZE);
                int cut = Math.max(word.lastIndexOf('/', fit - 1), word.lastIndexOf('\\', fit - 1)) + 1;
                if (cut <= 0) {
                    cut = fit;
                }
                lines.add(word.substring(0, cut));
                word = word.substring(cut);
            }
            line = word;
        }
        lines.add(line);
        return lines;
    }

    /**
     * The length of the longest start of {@code text} that fits, at least one character.
     */
    private static int fit(GlSplashRenderer<?, ?> canvas, String text, float width, float size) {
        int low = 1;
        int high = text.length();
        while (low < high) {
            int middle = (low + high + 1) >>> 1;
            if (canvas.width(text.substring(0, middle), size) <= width) {
                low = middle;
            } else {
                high = middle - 1;
            }
        }
        return low;
    }

    private static int mix(int from, int to, float amount) {
        int red = Math.round((from >> 16 & 255) + ((to >> 16 & 255) - (from >> 16 & 255)) * amount);
        int green = Math.round((from >> 8 & 255) + ((to >> 8 & 255) - (from >> 8 & 255)) * amount);
        int blue = Math.round((from & 255) + ((to & 255) - (from & 255)) * amount);
        return from & 0xFF000000 | red << 16 | green << 8 | blue;
    }

    public synchronized void pointer(float x, float y) {
        pointerX = x;
        pointerY = y;
        if (grab >= 0) {
            drag();
        }
    }

    /**
     * The pointer left the window, which ends a hover and a drag.
     */
    public synchronized void leave() {
        pointerX = -1;
        pointerY = -1;
        grab = -1;
    }

    public synchronized void press() {
        pressed = hovered();
        float right = SplashLayout.WIDTH - MARGIN;
        if (overflow > 0
                && pointerX >= right - PADDING
                && pointerX < right
                && pointerY >= PANEL_Y
                && pointerY < PANEL_Y + PANEL_HEIGHT) {
            // The thumb keeps the point it was grabbed by, and the track brings the thumb's middle to the pointer
            grab = pointerY >= thumbY && pointerY < thumbY + thumbHeight ? pointerY - thumbY : thumbHeight / 2;
            drag();
        }
    }

    /**
     * A button is chosen when the pointer goes down and up on it.
     */
    public synchronized void release() {
        int button = hovered();
        if (button >= 0 && button == pressed) {
            action = buttons[button];
        }
        pressed = -1;
        grab = -1;
    }

    /**
     * @param notches positive away from the player, which scrolls up
     */
    public synchronized void scroll(float notches) {
        scroll -= notches * SCROLL_STEP;
    }

    public synchronized void copied() {
        copiedUntil = System.nanoTime() + COPIED_NANOS;
    }

    /**
     * The button chosen since the last call, or null.
     */
    public synchronized @Nullable Action take() {
        Action action = this.action;
        this.action = null;
        return action;
    }

    synchronized void draw(GlSplashRenderer<?, ?> canvas) {
        SplashPalette palette = canvas.palette;
        float width = SplashLayout.WIDTH - MARGIN * 2;
        float indent = bullets ? INDENT : 0;
        if (canvas.font != wrappedFont) {
            wrap(canvas, width, indent);
        }

        canvas.text(title, MARGIN, TITLE_Y, TITLE_SIZE, palette.title());
        if (!shownSummary.isEmpty()) {
            canvas.text(shownSummary, SplashLayout.WIDTH - MARGIN - canvas.width(shownSummary, SUMMARY_SIZE),
                    TITLE_Y + (TITLE_SIZE - SUMMARY_SIZE) * BASELINE, SUMMARY_SIZE, palette.danger());
        }

        canvas.rect(MARGIN, PANEL_Y, width, PANEL_HEIGHT, PANEL_RADIUS, palette.track());
        float view = PANEL_HEIGHT - PADDING * 2;
        overflow = Math.max(0, contentHeight - view);
        scroll = Math.clamp(scroll, 0, overflow);
        canvas.clip(MARGIN, PANEL_Y + PADDING / 2, width, PANEL_HEIGHT - PADDING);
        float top = PANEL_Y + PADDING - scroll;
        for (Line line : lines) {
            float y = top + line.y();
            if (y + LINE_HEIGHT < PANEL_Y || y > PANEL_Y + PANEL_HEIGHT) {
                continue;
            }
            if (bullets && line.first()) {
                canvas.rect(MARGIN + PADDING, y + (LINE_HEIGHT - DOT) / 2, DOT, DOT, DOT / 2, palette.danger());
            }
            if (!line.text().isEmpty()) {
                canvas.text(line.text(), MARGIN + PADDING + indent + line.x(),
                        y + LINE_HEIGHT / 2 - CAP_MIDDLE * TEXT_SIZE, TEXT_SIZE,
                        line.heading() ? palette.accent() : palette.message());
            }
        }
        canvas.unclip();
        if (overflow > 0) {
            thumbHeight = Math.max(16, view * view / contentHeight);
            thumbY = PANEL_Y + PADDING + (view - thumbHeight) * scroll / overflow;
            canvas.rect(MARGIN + width - PADDING / 2 - SCROLLBAR_WIDTH, thumbY, SCROLLBAR_WIDTH, thumbHeight,
                    SCROLLBAR_WIDTH / 2, palette.faint());
        }

        boolean copied = System.nanoTime() - copiedUntil < 0;
        float x = SplashLayout.WIDTH - MARGIN;
        for (int i = buttons.length - 1; i >= 0; i--) {
            Action button = buttons[i];
            // The copy button keeps its width while it says Copied
            float labelWidth = button == Action.COPY
                    ? Math.max(canvas.width("Copy", BUTTON_SIZE), canvas.width("Copied", BUTTON_SIZE))
                    : canvas.width(button.label, BUTTON_SIZE);
            buttonWidth[i] = labelWidth + BUTTON_PADDING * 2;
            x -= buttonWidth[i];
            buttonX[i] = x;
            x -= BUTTON_GAP;
        }
        int hovered = hovered();
        for (int i = 0; i < buttons.length; i++) {
            Action button = buttons[i];
            // The last button is the way forward
            boolean primary = i == buttons.length - 1;
            int fill = primary
                    ? hovered == i ? mix(palette.accent(), palette.title(), 0.2F) : palette.accent()
                    : hovered == i ? palette.committed() : palette.track();
            canvas.rect(buttonX[i], BUTTON_Y, buttonWidth[i], BUTTON_HEIGHT, BUTTON_HEIGHT / 4, fill);
            String label = button == Action.COPY && copied ? "Copied" : button.label;
            canvas.text(label, buttonX[i] + (buttonWidth[i] - canvas.width(label, BUTTON_SIZE)) / 2,
                    BUTTON_Y + BUTTON_HEIGHT / 2 - CAP_MIDDLE * BUTTON_SIZE, BUTTON_SIZE,
                    primary ? palette.background() : palette.message());
        }
    }

    private void drag() {
        float track = PANEL_HEIGHT - PADDING * 2 - thumbHeight;
        scroll = Math.clamp((pointerY - grab - PANEL_Y - PADDING) / track * overflow, 0, overflow);
    }

    private int hovered() {
        if (pointerY < BUTTON_Y || pointerY >= BUTTON_Y + BUTTON_HEIGHT) {
            return -1;
        }
        for (int i = 0; i < buttons.length; i++) {
            if (pointerX >= buttonX[i] && pointerX < buttonX[i] + buttonWidth[i]) {
                return i;
            }
        }
        return -1;
    }

    private void wrap(GlSplashRenderer<?, ?> canvas, float width, float indent) {
        // A long summary ends in an ellipsis before it reaches the title
        float room = width - canvas.width(title, TITLE_SIZE) - SUMMARY_GAP;
        shownSummary = summary;
        if (canvas.width(summary, SUMMARY_SIZE) > room) {
            int fit = fit(canvas, summary, room - canvas.width("...", SUMMARY_SIZE), SUMMARY_SIZE);
            shownSummary = summary.substring(0, fit).stripTrailing() + "...";
        }
        List<Line> lines = new ArrayList<>();
        float text = width - PADDING * 2 - indent;
        float y = 0;
        for (String item : items) {
            boolean first = true;
            String[] paragraphs = item.split("\n");
            // Text the report lines up in columns with runs of spaces, which a proportional font can't follow
            FloatList columns = FloatList.create();
            for (String paragraph : paragraphs) {
                String[] cells = paragraph.strip().split(COLUMN_SPACES);
                for (int i = 0; cells.length > 1 && i < cells.length; i++) {
                    float cell = canvas.width(cells[i], TEXT_SIZE) + COLUMN_GAP;
                    if (i == columns.size()) {
                        columns.add(cell);
                    } else {
                        columns.set(i, Math.max(columns.get(i), cell));
                    }
                }
            }
            float table = 0;
            for (int i = 0; i < columns.size(); i++) {
                table += columns.get(i);
            }
            for (String paragraph : paragraphs) {
                boolean heading = !bullets && paragraph.startsWith(HEADING) && paragraph.endsWith(" ==");
                String shown = heading
                        ? paragraph.substring(HEADING.length(), paragraph.length() - 3)
                        : paragraph.strip();
                float lead = (paragraph.length() - paragraph.stripLeading().length()) / 4F * INDENT;
                String[] cells = shown.split(COLUMN_SPACES);
                if (!heading && cells.length > 1 && lead + table <= text) {
                    float x = lead;
                    for (int i = 0; i < cells.length; i++) {
                        lines.add(new Line(cells[i], x, y, first && i == 0, false));
                        x += columns.get(i);
                    }
                    first = false;
                    y += LINE_HEIGHT;
                    continue;
                }
                for (String wrapped : wrap(canvas, String.join(" ", cells), text - lead)) {
                    lines.add(new Line(wrapped, lead, y, first, heading));
                    first = false;
                    y += LINE_HEIGHT;
                }
            }
            y += PROBLEM_GAP;
        }
        this.lines = lines;
        contentHeight = Math.max(0, y - PROBLEM_GAP);
        wrappedFont = canvas.font;
    }

    public enum Action {

        RESTART("Restart"),
        OPEN_MODS("Open mods folder"),
        OPEN_REPORT("Open crash report"),
        COPY("Copy"),
        QUIT("Quit");

        private final String label;

        Action(String label) {
            this.label = label;
        }

    }

    /**
     * @param x from the panel's text edge
     */
    private record Line(String text, float x, float y, boolean first, boolean heading) { }

}
