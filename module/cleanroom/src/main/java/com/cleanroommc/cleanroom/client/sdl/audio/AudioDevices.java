/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.client.sdl.audio;

import com.cleanroommc.cleanroom.client.sdl.SDL;
import com.cleanroommc.cleanroom.client.sdl.events.AudioDeviceEvent;
import com.cleanroommc.cleanroom.client.sdl.internal.NativeLists;
import com.cleanroommc.vectra.api.list.objs.ObjList;

import com.google.common.base.Strings;

import org.lwjgl.sdl.SDLAudio;
import org.lwjgl.sdl.SDLEvents;
import org.lwjgl.sdl.SDLInit;
import org.lwjgl.sdl.SDL_AudioDeviceEvent;
import org.lwjgl.sdl.SDL_Event;

/**
 * Audio endpoints and their hotplug events. First use initializes {@code SDL_INIT_AUDIO}.
 *
 * <p>This is an enumerator, not a mixer. SDL never opens a device here, so it costs one backend
 * connection beside OpenAL's and nothing more.
 *
 * <p>This exists because OpenAL cannot report that a device appeared, went away, or stopped being the system default.
 */
public final class AudioDevices {

    static final AudioDevices INSTANCE = new AudioDevices();

    private boolean started;
    private String defaultPlayback = "";

    private AudioDevices() { }

    private static String readDefaultPlayback() {
        return Strings.nullToEmpty(SDLAudio.SDL_GetAudioDeviceName(SDLAudio.SDL_AUDIO_DEVICE_DEFAULT_PLAYBACK));
    }

    public ObjList<AudioDevice> playback() {
        ensure();
        return NativeLists.ids(SDLAudio.SDL_GetAudioPlaybackDevices(), id -> new AudioDevice(id, false));
    }

    public ObjList<AudioDevice> recording() {
        ensure();
        return NativeLists.ids(SDLAudio.SDL_GetAudioRecordingDevices(), id -> new AudioDevice(id, true));
    }

    public AudioDevice byId(int id) {
        ensure();
        for (AudioDevice device : playback()) {
            if (device.id() == id) {
                return device;
            }
        }
        for (AudioDevice device : recording()) {
            if (device.id() == id) {
                return device;
            }
        }
        return null;
    }

    /**
     * @return the name of the device SDL would open as the default playback endpoint, or {@code ""}
     */
    public String defaultPlaybackName() {
        ensure();
        return readDefaultPlayback();
    }

    synchronized void ensure() {
        if (started) {
            return;
        }
        SDL.ensureSubsystem(SDLInit.SDL_INIT_AUDIO);
        started = true;
        defaultPlayback = readDefaultPlayback();
    }

    synchronized void dispatch(SDL_Event event) {
        if (!started) {
            return;
        }
        int type = event.type();
        SDL_AudioDeviceEvent device = event.adevice();
        int id = device.which();
        boolean recording = device.recording();
        long timestampNs = device.timestamp();
        switch (type) {
            case SDLEvents.SDL_EVENT_AUDIO_DEVICE_ADDED ->
                    SDL.events().post(new AudioDeviceEvent.Added(id, timestampNs, new AudioDevice(id, recording)));
            case SDLEvents.SDL_EVENT_AUDIO_DEVICE_REMOVED ->
                    SDL.events().post(new AudioDeviceEvent.Removed(id, timestampNs, recording));
            case SDLEvents.SDL_EVENT_AUDIO_DEVICE_FORMAT_CHANGED -> {
                SDL.events().post(new AudioDeviceEvent.FormatChanged(id, timestampNs, new AudioDevice(id, recording)));
                return;
            }
            default -> {
                return;
            }
        }
        checkDefaultPlayback(timestampNs);
    }

    synchronized void reset() {
        started = false;
        defaultPlayback = "";
    }

    private void checkDefaultPlayback(long timestampNs) {
        String current = readDefaultPlayback();
        if (current.equals(defaultPlayback)) {
            return;
        }
        String previous = defaultPlayback;
        defaultPlayback = current;
        SDL.events().post(new AudioDeviceEvent.DefaultChanged(timestampNs, previous, current));
    }

}
