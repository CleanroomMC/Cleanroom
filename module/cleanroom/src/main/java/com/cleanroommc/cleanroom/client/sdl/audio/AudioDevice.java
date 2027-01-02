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

import com.cleanroommc.cleanroom.util.Named;

import com.google.common.base.Strings;

import org.lwjgl.sdl.SDLAudio;
import org.lwjgl.sdl.SDL_AudioSpec;
import org.lwjgl.system.MemoryStack;

import java.nio.IntBuffer;

/**
 * One audio endpoint SDL knows about.
 *
 * <p>Enumeration only. Nothing here opens the device, and Minecraft's sound engine still goes through
 * OpenAL; SDL is used because OpenAL has no way to report that a device appeared or went away.
 */
public final class AudioDevice implements Named {

    private final int id;
    private final boolean recording;

    AudioDevice(int id, boolean recording) {
        this.id = id;
        this.recording = recording;
    }

    public int id() {
        return id;
    }

    public boolean recording() {
        return recording;
    }

    @Override
    public String name() {
        return Strings.nullToEmpty(SDLAudio.SDL_GetAudioDeviceName(id));
    }

    public boolean physical() {
        return SDLAudio.SDL_IsAudioDevicePhysical(id);
    }

    public Format format() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            SDL_AudioSpec spec = SDL_AudioSpec.calloc(stack);
            IntBuffer frames = stack.mallocInt(1);
            if (!SDLAudio.SDL_GetAudioDeviceFormat(id, spec, frames)) {
                return null;
            }
            return new Format(spec.format(), spec.channels(), spec.freq(), frames.get(0));
        }
    }

    @Override
    public String toString() {
        return "AudioDevice[" + id + ", " + name() + (recording ? ", recording]" : ", playback]");
    }

    /**
     * @param sampleRate frames per second
     * @param bufferFrames the device's buffer size, which is what latency is measured in
     */
    public record Format(int format, int channels, int sampleRate, int bufferFrames) {

        /**
         * @return SDL's name for the sample format, such as {@code "SDL_AUDIO_F32LE"}
         */
        public String formatName() {
            return Strings.nullToEmpty(SDLAudio.SDL_GetAudioFormatName(format));
        }

    }

}
