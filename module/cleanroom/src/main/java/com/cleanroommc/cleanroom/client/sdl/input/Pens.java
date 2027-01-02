/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.sdl.input;

import com.cleanroommc.cleanroom.client.sdl.SDL;
import com.cleanroommc.cleanroom.client.sdl.events.PenEvent;

import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLPen;
import org.lwjgl.sdl.SDL_Event;
import org.lwjgl.sdl.SDL_PenAxisEvent;
import org.lwjgl.sdl.SDL_PenButtonEvent;
import org.lwjgl.sdl.SDL_PenMotionEvent;
import org.lwjgl.sdl.SDL_PenProximityEvent;
import org.lwjgl.sdl.SDL_PenTouchEvent;

import java.nio.IntBuffer;

/**
 * Drawing tablets. No extra SDL subsystem as video already delivers the events.
 *
 * <p>SDL3 has no pen enumeration call, only {@code SDL_GetPenDeviceType}.
 * A tablet that has been plugged in but never hovered is invisible here.
 * {@link #list()} holds every pen seen in proximity so far, most recently added last.
 */
public final class Pens extends Devices<Pen> {

    Pens() {
        super(0);
    }

    public PenType type(int pen) {
        return PenType.of(SDLPen.SDL_GetPenDeviceType(pen));
    }

    /**
     * Pens have no subsystem to start and no enumeration.
     */
    @Override
    protected void ensure() { }

    @Override
    protected IntBuffer connected() {
        return null;
    }

    @Override
    protected Pen create(int id) {
        return new Pen(id);
    }

    @Override
    protected void close(Pen pen) { }

    synchronized void handle(SDL_Event event) {
        int type = event.type();
        switch (type) {
            case SDLEvents.SDL_EVENT_PEN_PROXIMITY_IN, SDLEvents.SDL_EVENT_PEN_PROXIMITY_OUT -> {
                SDL_PenProximityEvent proximity = event.pproximity();
                boolean in = type == SDLEvents.SDL_EVENT_PEN_PROXIMITY_IN;
                open(proximity.which()).proximity(in);
                SDL.events()
                        .post(new PenEvent.Proximity(proximity.which(), proximity.windowID(), proximity.timestamp(),
                                in));
            }
            case SDLEvents.SDL_EVENT_PEN_DOWN, SDLEvents.SDL_EVENT_PEN_UP -> {
                SDL_PenTouchEvent touch = event.ptouch();
                boolean down = type == SDLEvents.SDL_EVENT_PEN_DOWN;
                open(touch.which()).position(touch.x(), touch.y(), touch.pen_state());
                SDL.events()
                        .post(down
                                        ? new PenEvent.Down(touch.which(), touch.windowID(), touch.timestamp(),
                                                touch.x(), touch.y(), touch.pen_state(), touch.eraser())
                                        : new PenEvent.Up(touch.which(), touch.windowID(), touch.timestamp(), touch.x(),
                                                touch.y(), touch.pen_state(), touch.eraser()));
            }
            case SDLEvents.SDL_EVENT_PEN_MOTION -> {
                SDL_PenMotionEvent motion = event.pmotion();
                open(motion.which()).position(motion.x(), motion.y(), motion.pen_state());
                SDL.events()
                        .post(new PenEvent.Motion(motion.which(), motion.windowID(), motion.timestamp(), motion.x(),
                                motion.y(), motion.pen_state()));
            }
            case SDLEvents.SDL_EVENT_PEN_BUTTON_DOWN, SDLEvents.SDL_EVENT_PEN_BUTTON_UP -> {
                SDL_PenButtonEvent button = event.pbutton();
                open(button.which()).position(button.x(), button.y(), button.pen_state());
                SDL.events()
                        .post(new PenEvent.Button(button.which(), button.windowID(), button.timestamp(), button.x(),
                                button.y(), button.pen_state(), button.button() & 0xFF, button.down()));
            }
            case SDLEvents.SDL_EVENT_PEN_AXIS -> {
                SDL_PenAxisEvent axis = event.paxis();
                PenAxis kind = PenAxis.of(axis.axis());
                if (kind == null) {
                    return;
                }
                Pen pen = open(axis.which());
                pen.position(axis.x(), axis.y(), axis.pen_state());
                pen.axis(kind, axis.value());
                SDL.events()
                        .post(new PenEvent.Axis(axis.which(), axis.windowID(), axis.timestamp(), axis.x(), axis.y(),
                                axis.pen_state(), kind, axis.value()));
            }
            default -> { }
        }
    }

}
