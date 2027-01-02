package com.cleanroommc.cleanroom.compute;

import com.cleanroommc.cleanroom.client.sdl.SDL;
import com.cleanroommc.cleanroom.client.sdl.Window;
import com.cleanroommc.cleanroom.compute.errors.ComputeException;
import com.cleanroommc.cleanroom.compute.events.RegisterComputeProgramsEvent;
import com.cleanroommc.cleanroom.compute.utils.ErrorUtils;
import com.cleanroommc.cleanroom.event.Events;

import it.unimi.dsi.fastutil.PriorityQueue;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import it.unimi.dsi.fastutil.objects.ObjectHeapPriorityQueue;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.lwjgl.PointerBuffer;
import org.lwjgl.opencl.APPLEGLSharing;
import org.lwjgl.opencl.CL;
import org.lwjgl.opencl.CL10;
import org.lwjgl.opencl.CL20;
import org.lwjgl.opencl.CL30;
import org.lwjgl.opencl.CLCapabilities;
import org.lwjgl.opencl.KHRGLSharing;
import org.lwjgl.opengl.CGL;
import org.lwjgl.opengl.GLX;
import org.lwjgl.opengl.GLX12;
import org.lwjgl.opengl.WGL;
import org.lwjgl.sdl.SDLVideo;
import org.lwjgl.system.Configuration;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;

/**
 * <p><i>Internal Class</i></p>
 * <p>Class for static methods for initialising OpenCL.</p>
 *
 * @author EΣrie
 */
public final class ComputeSetup {

    private ComputeSetup() { }

    /**
     * Starts OpenCL and compiles the programs that mods register. The driver stays untouched when there are none.
     *
     * @param client whether to try sharing the current OpenGL context
     */
    public static void start(boolean client) {
        if (!ComputeConfig.enabled) {
            return;
        }
        RegisterComputeProgramsEvent event = Events.post(new RegisterComputeProgramsEvent());
        if (event.locations().isEmpty()) {
            return;
        }
        Configuration.OPENCL_EXPLICIT_INIT.set(true);
        initOpenCL(LogManager.getLogger("Compute"), client);
        if (Compute.isAvailable()) {
            event.locations().forEach(Compute.instance()::registerProgram);
            Compute.instance().compilePrograms();
        }
    }

    /**
     * Init function
     *
     * @param logger The logger
     * @param client Whether to try sharing the current OpenGL context.
     * @author EΣrie
     */
    static void initOpenCL(Logger logger, boolean client) {
        logger.info("Initializing OpenCL");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            CL.create();
            logger.info("Selecting OpenCL Platform");
            IntBuffer numPlatforms = stack.mallocInt(1);
            if (CL10.clGetPlatformIDs(null, numPlatforms) != CL10.CL_SUCCESS || numPlatforms.get(0) == 0) {
                throw new ComputeException("No OpenCL platform available.");
            }
            PointerBuffer platforms = stack.mallocPointer(numPlatforms.get(0));
            if (CL10.clGetPlatformIDs(platforms, numPlatforms) != CL10.CL_SUCCESS) {
                throw new ComputeException("Could not enumerate OpenCL platforms.");
            }
            PriorityQueue<Platform> platformSort = new ObjectHeapPriorityQueue<>(numPlatforms.get(0),
                    Comparator.reverseOrder());
            IntBuffer count = stack.mallocInt(1);
            for (int i = 0; i < numPlatforms.get(0); i++) {
                if (CL10.clGetDeviceIDs(platforms.get(i), CL10.CL_DEVICE_TYPE_ALL, null, count) != CL10.CL_SUCCESS
                        || count.get(0) == 0) {
                    continue;
                }
                String name = getPlatformAttribute(CL10.CL_PLATFORM_NAME, platforms.get(i), stack);
                String version = getPlatformAttribute(CL10.CL_PLATFORM_VERSION, platforms.get(i), stack);
                platformSort.enqueue(new Platform(platforms.get(i), name,
                        Integer.parseInt(String.valueOf(version.charAt(7))),
                        Integer.parseInt(String.valueOf(version.charAt(9))),
                        name.contains("CUDA") || version.contains("CUDA")));
            }
            if (platformSort.isEmpty()) {
                throw new ComputeException("No OpenCL devices available.");
            }
            Platform platform = platformSort.first();
            CLCapabilities platformCapabilities = CL.createPlatformCapabilities(platform.pointer);
            IntBuffer erret = stack.mallocInt(1);
            PointerBuffer devices = stack.mallocPointer(1);
            long sharedContext = 0;
            CLCapabilities sharedDevice = null;
            if (client) {
                boolean apple = org.lwjgl.system.Platform.get() == org.lwjgl.system.Platform.MACOSX;
                PointerBuffer properties = stack.mallocPointer(7);
                PointerBuffer size = stack.mallocPointer(1);
                while (!platformSort.isEmpty()) {
                    Platform candidate = platformSort.dequeue();
                    CLCapabilities caps = candidate == platform
                            ? platformCapabilities
                            : CL.createPlatformCapabilities(candidate.pointer);
                    if (apple
                            ? !caps.cl_APPLE_gl_sharing || CL.getICD().clGetGLContextInfoAPPLE == 0
                            : !caps.cl_khr_gl_sharing || CL.getICD().clGetGLContextInfoKHR == 0) {
                        continue;
                    }

                    long context = 0;
                    try {
                        properties.clear();
                        if (!apple) {
                            properties.put(CL10.CL_CONTEXT_PLATFORM).put(candidate.pointer);
                        }
                        appendGLContexts(properties, candidate.cuda);
                        properties.put(0).flip();
                        int status;
                        if (apple) {
                            // CGL chooses the devices when creating the share-group context.
                            context = CL10.nclCreateContext(properties.address(), 0, 0, 0, 0,
                                    MemoryUtil.memAddress(erret));
                            if (context == 0 || erret.get(0) != CL10.CL_SUCCESS) {
                                continue;
                            }
                            status = APPLEGLSharing.clGetGLContextInfoAPPLE(context, CGL.CGLGetCurrentContext(),
                                    APPLEGLSharing.CL_CGL_DEVICE_FOR_CURRENT_VIRTUAL_SCREEN_APPLE, devices, size);
                        } else {
                            status = KHRGLSharing.clGetGLContextInfoKHR(properties,
                                    KHRGLSharing.CL_CURRENT_DEVICE_FOR_GL_CONTEXT_KHR, devices, size);
                        }
                        // A successful query may still report that no device matches.
                        if (status != CL10.CL_SUCCESS
                                || size.get(0) != PointerBuffer.POINTER_SIZE
                                || devices.get(0) == 0) {
                            continue;
                        }
                        CLCapabilities owner = CL.createDeviceCapabilities(devices.get(0), caps);
                        if (apple ? !owner.cl_APPLE_gl_sharing : !owner.cl_khr_gl_sharing) {
                            continue;
                        }
                        if (!apple) {
                            context = CL10.clCreateContext(properties, devices, null, 0, erret);
                            if (context == 0 || erret.get(0) != CL10.CL_SUCCESS) {
                                continue;
                            }
                        }
                        platform = candidate;
                        platformCapabilities = caps;
                        sharedContext = context;
                        sharedDevice = owner;
                        break;
                    } catch (IllegalStateException | LinkageError e) {
                        logger.debug("Could not share the OpenGL context on {}", candidate.name.trim(), e);
                    } finally {
                        if (context != 0 && sharedContext == 0) {
                            CL10.clReleaseContext(context);
                        }
                    }
                }
            }

            // Preserve the usual device preference for servers and clients without a GL match.
            if (sharedContext == 0) {
                if (client) {
                    logger.info("No matching OpenCL device for OpenGL, continuing without GL sharing");
                }
                long type = platform.cuda ? CL10.CL_DEVICE_TYPE_GPU : CL10.CL_DEVICE_TYPE_DEFAULT;
                if (platform.cuda) {
                    if (CL10.clGetDeviceIDs(platform.pointer, type, null, count) != CL10.CL_SUCCESS
                            || count.get(0) == 0) {
                        throw new ComputeException("No OpenCL GPU available.");
                    }
                    devices = stack.mallocPointer(count.get(0));
                }
                if (CL10.clGetDeviceIDs(platform.pointer, type, devices, (IntBuffer) null) != CL10.CL_SUCCESS) {
                    throw new ComputeException("Could not enumerate OpenCL devices.");
                }
            }
            logger.info("Selected OpenCL platform: {}", platform.name.trim());
            List<Device> deviceArray = new ObjectArrayList<>(devices.capacity());
            for (int i = 0; i < devices.capacity(); i++) {
                long deviceHandle = devices.get(i);
                CLCapabilities deviceCapabilities = sharedDevice != null
                        ? sharedDevice
                        : CL.createDeviceCapabilities(deviceHandle, platformCapabilities);

                IntBuffer imageSupport = stack.mallocInt(1);
                CL10.clGetDeviceInfo(deviceHandle, CL10.CL_DEVICE_IMAGE_SUPPORT, imageSupport, null);

                PointerBuffer len = stack.mallocPointer(1);
                CL10.clGetDeviceInfo(deviceHandle, CL10.CL_DEVICE_MAX_WORK_ITEM_SIZES, (PointerBuffer) null, len);
                long[] maxWorkItemSizes = new long[(int) len.get(0) / PointerBuffer.POINTER_SIZE];
                CL10.clGetDeviceInfo(deviceHandle, CL10.CL_DEVICE_MAX_WORK_ITEM_SIZES, maxWorkItemSizes, len);

                long[] maxWorkGroupSize = new long[1];
                CL10.clGetDeviceInfo(deviceHandle, CL10.CL_DEVICE_MAX_WORK_GROUP_SIZE, maxWorkGroupSize, null);

                int preferredDeviceQueueSize = -1;
                int maxDeviceQueueSize = -1;

                if (platform.versionMajor >= 2) {
                    IntBuffer preferredDeviceQueueSizeBuffer = stack.mallocInt(1);
                    IntBuffer maxDeviceQueueSizeBuffer = stack.mallocInt(1);
                    CL10.clGetDeviceInfo(deviceHandle, CL20.CL_DEVICE_QUEUE_ON_DEVICE_PREFERRED_SIZE,
                            preferredDeviceQueueSizeBuffer, null);
                    CL10.clGetDeviceInfo(deviceHandle, CL20.CL_DEVICE_QUEUE_ON_DEVICE_MAX_SIZE,
                            maxDeviceQueueSizeBuffer, null);
                    preferredDeviceQueueSize = preferredDeviceQueueSizeBuffer.get(0);
                    maxDeviceQueueSize = maxDeviceQueueSizeBuffer.get(0);
                }

                boolean pipeSupport = deviceCapabilities.OpenCL20;
                if (deviceCapabilities.OpenCL30) {
                    IntBuffer supported = stack.callocInt(1);
                    int error = CL10.clGetDeviceInfo(deviceHandle, CL30.CL_DEVICE_PIPE_SUPPORT, supported, null);
                    pipeSupport = error == CL10.CL_SUCCESS && supported.get(0) != 0;
                }

                deviceArray.add(new Device(deviceHandle, deviceCapabilities, maxWorkItemSizes, maxWorkGroupSize[0],
                        imageSupport.get(0) != 0, deviceCapabilities.cl_khr_mipmap_image, pipeSupport,
                        preferredDeviceQueueSize, maxDeviceQueueSize));
            }
            final long ctx = sharedContext != 0
                    ? sharedContext
                    : CL10.clCreateContext(stack.pointers(CL10.CL_CONTEXT_PLATFORM, platform.pointer, 0), devices, null,
                            0, erret);
            ErrorUtils.check(erret.get(0), "clCreateContext");
            Compute.init(logger, platformCapabilities, ctx, sharedContext != 0, deviceArray.toArray(Device[]::new));
            // NVIDIA hangs the exiting process unless a shared context is released, and only after the OpenGL context is gone
            if (sharedContext != 0) {
                Runtime.getRuntime().addShutdownHook(new Thread(Compute.instance()::close, "Compute shutdown"));
            }
            logger.info("OpenCL is ready");
        } catch (RuntimeException | LinkageError e) {
            logger.warn("Could not start OpenCL, continuing without it", e);
        }
    }

    /**
     * Gets on OpenCL platform attribute.
     *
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
     *
     * @param properties The properties to add OpenGL contexts to.
     * @param nvidia Whether the platform is NVIDIA's.
     * @author EΣrie
     */
    @SideOnly(Side.CLIENT)
    private static void appendGLContexts(PointerBuffer properties, boolean nvidia) {
        long ctx;
        long display;
        switch (org.lwjgl.system.Platform.get()) {
            case WINDOWS -> {
                ctx = WGL.wglGetCurrentContext(null);
                if (ctx == 0) {
                    throw new IllegalStateException("Can't acquire WGL context.");
                }
                ctx = gameContext(ctx);
                display = WGL.wglGetCurrentDC();
                if (display == 0) {
                    throw new IllegalStateException("Can't acquire WGL display.");
                }
                properties.put(KHRGLSharing.CL_GL_CONTEXT_KHR);
                properties.put(ctx);
                properties.put(KHRGLSharing.CL_WGL_HDC_KHR);
                properties.put(display);
                return;
            }
            case LINUX, FREEBSD -> {
                ctx = GLX.glXGetCurrentContext();
                if (ctx == 0) {
                    ctx = SDLVideo.SDL_GL_GetCurrentContext();
                    if (ctx == 0) {
                        throw new IllegalStateException("This machine failed to acquire a video context for both X11 "
                                        + "(GLX/EGL) & Wayland (EGL).");
                    }
                    // NVIDIA accepts the EGL context, then crashes inside the driver on the first shared object
                    if (nvidia) {
                        throw new IllegalStateException("NVIDIA cannot share an EGL context.");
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
                ctx = gameContext(ctx);
                display = GLX12.glXGetCurrentDisplay();
                if (display == 0) {
                    throw new IllegalStateException("Can't acquire GLX display.");
                }
                properties.put(KHRGLSharing.CL_GL_CONTEXT_KHR);
                properties.put(ctx);
                properties.put(KHRGLSharing.CL_GLX_DISPLAY_KHR);
                properties.put(display);
                return;
            }
            case MACOSX -> {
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
            default -> throw new IllegalStateException("Can't share with OpenGL on this platform.");
        }
    }

    /**
     * Mods load on a context that goes away with the splash screen, and a driver that shares it crashes afterwards.
     */
    @SideOnly(Side.CLIENT)
    private static long gameContext(long current) {
        Window window = SDL.window();
        return window == null || window.glContext() == 0 ? current : window.glContext();
    }

    /**
     * The platform class.
     *
     * @param pointer The platform pointer.
     * @param name Name of the platform.
     * @param versionMajor The major version of the platform.
     * @param versionMinor The minor version of the platform.
     * @param cuda Is this NVidia?
     */
    private record Platform(long pointer, String name, int versionMajor, int versionMinor, boolean cuda)
            implements Comparable<Platform> {

        @Override
        public int compareTo(ComputeSetup.Platform o) {
            return ((versionMajor * 10) + versionMinor + (cuda ? 1 : 0))
                    - ((o.versionMajor * 10) + o.versionMinor + (o.cuda ? 1 : 0));
        }

    }

}
