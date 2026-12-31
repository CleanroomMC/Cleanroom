package com.cleanroommc.compute;

import com.cleanroommc.compute.errors.InvalidPlatformError;
import com.cleanroommc.compute.errors.UnavaliableDeviceError;
import com.cleanroommc.compute.events.RegisterComputeProgramsEvent;
import it.unimi.dsi.fastutil.PriorityQueue;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectHeapPriorityQueue;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.apache.logging.log4j.Logger;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opencl.*;
import org.lwjgl.opengl.CGL;
import org.lwjgl.opengl.GLX;
import org.lwjgl.opengl.GLX12;
import org.lwjgl.opengl.WGL;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.sdl.SDLVideo;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;

/**
 * <p><i>Internal Class</i></p>
 * <p>Class for static methods for initialising OpenCL.</p>
 * @author EΣrie
 */
public class ComputeSetup {
    /**
     * Init function
     * @param LOGGER The logger
     * @param client Is this on client (if yes, turn on GL Sharing)
     * @author EΣrie
     */
    public static void initOpenCL(Logger LOGGER, boolean client) {
        LOGGER.info("Initializing OpenCL");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            CL.create();
            LOGGER.info("Selecting OpenCL Platform");
            IntBuffer numPlatforms = stack.mallocInt(1);
            PointerBuffer platforms;
            CL10.clGetPlatformIDs(null, numPlatforms);
            platforms = stack.mallocPointer(numPlatforms.get(0));
            CL10.clGetPlatformIDs(platforms, numPlatforms);
            PriorityQueue<Platform> platformSort = new ObjectHeapPriorityQueue<>(numPlatforms.get(0), Comparator.reverseOrder());
            for (int i = 0; i < numPlatforms.get(0); i++) {
                String name = getPlatformAttribute(CL10.CL_PLATFORM_NAME, platforms.get(i), stack);
                String version = getPlatformAttribute(CL10.CL_PLATFORM_VERSION, platforms.get(i), stack);
                platformSort.enqueue(new Platform(platforms.get(i),
                        name,
                        Integer.parseInt(String.valueOf(version.charAt(7))),
                        Integer.parseInt(String.valueOf(version.charAt(9))),
                        name.contains("CUDA") || version.contains("CUDA")
                ));
            }
            Platform platform = platformSort.first();
            CLCapabilities platformCapabilities = CL.createPlatformCapabilities(platform.pointer);
            LOGGER.info("Selected OpenCL platform: {}", platform.name.trim());
            LOGGER.info("Selecting OpenCL Devices");
            PointerBuffer devices;
            if (platform.cuda) {
                IntBuffer deviceCount = stack.mallocInt(1);
                CL10.clGetDeviceIDs(platform.pointer, CL10.CL_DEVICE_TYPE_GPU, null, deviceCount);
                devices = stack.mallocPointer(deviceCount.get(0));
                deviceCount.rewind();
                CL10.clGetDeviceIDs(platform.pointer, CL10.CL_DEVICE_TYPE_GPU, devices, deviceCount);
            } else {
                devices = stack.mallocPointer(1);
                CL10.clGetDeviceIDs(platform.pointer, CL10.CL_DEVICE_TYPE_DEFAULT, devices, new int[]{1});
            }
            devices.rewind();
            List<Device> deviceArray = new ObjectArrayList<>(devices.capacity());
            for (int i = 0; i < devices.capacity(); i++) {
                long deviceHandle = devices.get(i);
                CLCapabilities deviceCapabilities = CL.createDeviceCapabilities(deviceHandle, platformCapabilities);

                IntBuffer imageSupport = stack.mallocInt(1);
                CL10.clGetDeviceInfo(deviceHandle, CL10.CL_DEVICE_IMAGE_SUPPORT, imageSupport, null);

                PointerBuffer len = stack.mallocPointer(1);
                CL10.clGetDeviceInfo(deviceHandle, CL10.CL_DEVICE_MAX_WORK_ITEM_SIZES, (PointerBuffer) null, len);
                long[] maxWorkItemSizes = new long[(int) len.get(0)];
                CL10.clGetDeviceInfo(deviceHandle, CL10.CL_DEVICE_MAX_WORK_ITEM_SIZES, maxWorkItemSizes, len);

                long[] maxWorkGroupSize = new long[1];
                CL10.clGetDeviceInfo(deviceHandle, CL10.CL_DEVICE_MAX_WORK_GROUP_SIZE, maxWorkGroupSize, null);

                int preferredDeviceQueueSize = -1;
                int maxDeviceQueueSize = -1;

                if (platform.versionMajor >= 2) {
                    IntBuffer preferredDeviceQueueSizeBuffer = stack.mallocInt(1);
                    IntBuffer maxDeviceQueueSizeBuffer = stack.mallocInt(1);
                    CL10.clGetDeviceInfo(deviceHandle, CL20.CL_DEVICE_QUEUE_ON_DEVICE_PREFERRED_SIZE, preferredDeviceQueueSizeBuffer, null);
                    CL10.clGetDeviceInfo(deviceHandle, CL20.CL_DEVICE_QUEUE_ON_DEVICE_MAX_SIZE, maxDeviceQueueSizeBuffer, null);
                    preferredDeviceQueueSize = preferredDeviceQueueSizeBuffer.get(0);
                    maxDeviceQueueSize = maxDeviceQueueSizeBuffer.get(0);
                }

                boolean pipeSupport = deviceCapabilities.OpenCL20;
                if (deviceCapabilities.OpenCL30) {
                    IntBuffer supported = stack.callocInt(1);
                    int error = CL10.clGetDeviceInfo(deviceHandle, CL30.CL_DEVICE_PIPE_SUPPORT, supported, null);
                    pipeSupport = error == CL10.CL_SUCCESS && supported.get(0) != 0;
                }

                boolean supportsGLSharing = deviceCapabilities.cl_khr_gl_sharing | deviceCapabilities.cl_khr_gl_sharing;

                if (client && !supportsGLSharing) {
                    deviceArray.add(new Device(deviceHandle,
                            deviceCapabilities,
                            maxWorkItemSizes,
                            maxWorkGroupSize[0],
                            imageSupport.get(0) != 0,
                            deviceCapabilities.cl_khr_mipmap_image,
                            pipeSupport,
                            preferredDeviceQueueSize,
                            maxDeviceQueueSize));
                }
            }
            PointerBuffer devicesFiltered = stack.mallocPointer(deviceArray.size());
            for (Device device : deviceArray) {
                devicesFiltered.put(device.handle());
            }
            devicesFiltered.rewind();
            LOGGER.info("Creating OpenCL Context");
            IntBuffer erret = stack.mallocInt(1);
            PointerBuffer properties = stack.mallocPointer(3 + (client ? 4 : 0));
            properties.put(CL10.CL_CONTEXT_PLATFORM);
            properties.put(platform.pointer);
            if (client) {
                LOGGER.info("Attaching OpenGL Context");
                appendGLContexts(properties);
            }
            properties.put(0);
            properties.rewind();
            final long ctx = CL10.clCreateContext(properties, devicesFiltered, null, 0, erret);
            if (ctx < 0) {
                switch(erret.get(0)) {
                    case CL10.CL_INVALID_PLATFORM -> throw new InvalidPlatformError(String.format("Platform %s is invalid.", platform.name));
                    case CL10.CL_DEVICE_NOT_AVAILABLE -> throw new UnavaliableDeviceError("Device is not available.");
                    case CL10.CL_OUT_OF_RESOURCES, CL10.CL_OUT_OF_HOST_MEMORY -> throw new OutOfMemoryError("Not enough resources available to create OpenCL context.");
                    default -> throw new Error(String.format("Could not initialize OpenCL, error code %d", erret.get(0)));
                }
            }
            Compute.init(
                    LOGGER,
                    platformCapabilities,
                    ctx, client,
                    deviceArray.toArray(Device[]::new)
            );
            MinecraftForge.EVENT_BUS.post(new RegisterComputeProgramsEvent());
            Compute.instance().compilePrograms();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    Compute.instance().close();
                } finally {
                    CL10.clReleaseContext(ctx);
                    CL.destroy();
                }
            }));
        } catch (Throwable t) {
            LOGGER.info("Failed to initialize OpenCL, Cleanroom will continue on without it", t);
        }
        LOGGER.info("OpenCL Setup completed successfully");
    }

    /**
     * Gets on OpenCL platform attribute.
     * @param attribute The attribute to get.
     * @param platform The platform to get the attribute from.
     * @param stack MemoryStack
     * @return attribute value
     * @author EΣrie
     */
    private static String getPlatformAttribute(int attribute, long platform, MemoryStack stack) {
        PointerBuffer attributeSize = stack.mallocPointer(1);
        CL10.clGetPlatformInfo(platform, attribute, (ByteBuffer) null, attributeSize);
        ByteBuffer info = stack.malloc((int) attributeSize.get(0));
        CL10.clGetPlatformInfo(platform, attribute, info, attributeSize);
        return StandardCharsets.US_ASCII.decode(info).toString();
    }

    /**
     * Adds OpenGL contexts to the OpenCL properties.
     * @param properties The properties to add OpenGL contexts to.
     * @author EΣrie
     */
    @SideOnly(Side.CLIENT)
    private static void appendGLContexts(PointerBuffer properties) {
        long ctx;
        long display;
        switch (org.lwjgl.system.Platform.get()) {
            case WINDOWS:
                ctx = WGL.wglGetCurrentContext(null);
                if (ctx == 0) {
                    throw new IllegalStateException("Can't acquire WGL context.");
                }
                display = WGL.wglGetCurrentDC();
                if (display == 0) {
                    throw new IllegalStateException("Can't acquire WGL display.");
                }
                properties.put(KHRGLSharing.CL_GL_CONTEXT_KHR);
                properties.put(ctx);
                properties.put(KHRGLSharing.CL_WGL_HDC_KHR);
                properties.put(display);
                return;
            case LINUX, FREEBSD:
                ctx = GLX.glXGetCurrentContext();
                if (ctx == 0) {
                    ctx = SDLVideo.SDL_GL_GetCurrentContext();
                    if (ctx == 0) {
                        throw new IllegalStateException(
                                "This machine failed to acquire a video context for both X11 (GLX/EGL) & Wayland (EGL)."
                        );
                    }
                    display = SDLVideo.SDL_EGL_GetCurrentDisplay();
                    if (display == 0) {
                        throw new IllegalStateException("Can't acquire EGL display.");
                    }
                    properties.put(KHRGLSharing.CL_GL_CONTEXT_KHR);
                    properties.put(ctx);
                    properties.put(KHRGLSharing.CL_EGL_DISPLAY_KHR);
                    properties.put(display);
                    return;
                }
                display = GLX12.glXGetCurrentDisplay();
                if (display == 0) {
                    throw new IllegalStateException("Can't acquire GLX display.");
                }
                properties.put(KHRGLSharing.CL_GL_CONTEXT_KHR);
                properties.put(ctx);
                properties.put(KHRGLSharing.CL_GLX_DISPLAY_KHR);
                properties.put(display);
                return;
            case MACOSX:
                ctx = CGL.CGLGetCurrentContext();
                if (ctx == 0) {
                    throw new IllegalStateException("Can't acquire GLX context.");
                }
                display = CGL.CGLGetShareGroup(ctx);
                if (display == 0) {
                    throw new IllegalStateException("Can't acquire GLX share group.");
                }
                properties.put(APPLEGLSharing.CL_CONTEXT_PROPERTY_USE_CGL_SHAREGROUP_APPLE);
                properties.put(display);
        }
    }

    /**
     * The platform class.
     * @param pointer The platform pointer.
     * @param name Name of the platform.
     * @param versionMajor The major version of the platform.
     * @param versionMinor The minor version of the platform.
     * @param cuda Is this NVidia?
     */
    private record Platform(long pointer, String name, int versionMajor, int versionMinor, boolean cuda) implements Comparable<Platform> {

        @Override
        public int compareTo(ComputeSetup.Platform o) {
            return ((versionMajor*10) + versionMinor + (cuda ? 1 : 0)) - ((o.versionMajor*10) + o.versionMinor + (o.cuda ? 1 : 0));
        }
    }
}
