/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.sdl.events;

import com.cleanroommc.cleanroom.client.sdl.audio.AudioDevice;
import com.cleanroommc.cleanroom.event.Event;

/**
 * Audio endpoint hotplug, posted on {@link com.cleanroommc.cleanroom.client.sdl.SDL#events()}.
 *
 * <p>Playback uses OpenAL, which keeps the endpoint it opened when the system default changes.
 * Listen to {@link DefaultChanged} for that change.
 */
public abstract class AudioDeviceEvent implements Event {

    private final int id;
    private final long timestampNs;

    protected AudioDeviceEvent(int id, long timestampNs) {
        this.id = id;
        this.timestampNs = timestampNs;
    }

    public int id() {
        return this.id;
    }

    public long timestampNs() {
        return this.timestampNs;
    }

    public static class Added extends AudioDeviceEvent {

        private final AudioDevice device;

        public Added(int id, long timestampNs, AudioDevice device) {
            super(id, timestampNs);
            this.device = device;
        }

        public AudioDevice device() {
            return this.device;
        }

    }

    public static class Removed extends AudioDeviceEvent {

        private final boolean recording;

        public Removed(int id, long timestampNs, boolean recording) {
            super(id, timestampNs);
            this.recording = recording;
        }

        public boolean recording() {
            return this.recording;
        }

    }

    public static class FormatChanged extends AudioDeviceEvent {

        private final AudioDevice device;

        public FormatChanged(int id, long timestampNs, AudioDevice device) {
            super(id, timestampNs);
            this.device = device;
        }

        public AudioDevice device() {
            return this.device;
        }

    }

    public static class DefaultChanged extends AudioDeviceEvent {

        private final String previous;
        private final String current;

        public DefaultChanged(long timestampNs, String previous, String current) {
            super(0, timestampNs);
            this.previous = previous;
            this.current = current;
        }

        public String previous() {
            return this.previous;
        }

        public String current() {
            return this.current;
        }

    }

}
