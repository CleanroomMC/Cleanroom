/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.compatibility;

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.bedrock.ModDescriptor;
import com.cleanroommc.cleanroom.boot.bedrock.SourceFiles;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import zone.rong.imaginebreaker.Index;
import zone.rong.imaginebreaker.api.ImagineBreaker;

import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import sun.misc.Unsafe;

import net.minecraft.launchwrapper.Launch;
import net.minecraftforge.fml.common.asm.transformers.deobf.FMLDeobfuscatingRemapper;
import net.minecraftforge.fml.common.eventhandler.Event;
import net.minecraftforge.fml.common.eventhandler.EventPriority;

import java.io.File;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import javax.annotation.Nullable;

/**
 * Call targets that {@link JavaCompatibilityModule} redirects to.
 *
 * <p>
 * Field accessors mirror {@link Field}'s own names with the field as the first argument,
 * so call sites are redirected without reordering the stack.
 */
@SuppressWarnings("unused")
public final class CompatibilityHooks {

    private static final Field MODIFIERS;

    // A static int, so writes through the stand-in ignore their owner and land here
    private static int modifiers;

    static {
        try {
            MODIFIERS = CompatibilityHooks.class.getDeclaredField("modifiers");
            MODIFIERS.setAccessible(true);
        } catch (NoSuchFieldException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private CompatibilityHooks() { }

    /**
     * Java 12 hid {@code Field.modifiers}, which mods cleared {@code FINAL} through before a write. Final fields are
     * writable through the {@link Field} redirects here, so the stand-in only has to take the write.
     */
    public static Field getDeclaredField(Class<?> owner, String name) throws NoSuchFieldException {
        if (owner == Field.class && name.equals("modifiers")) {
            return MODIFIERS;
        }
        return owner.getDeclaredField(name);
    }

    public static Object get(Field field, Object owner) throws IllegalAccessException {
        if (Phase.is(field)) {
            return ((Event) owner).getPhase();
        }
        try {
            return Breaker.on(field).get(owner, field);
        } catch (IllegalArgumentException e) {
            return field.get(owner);
        }
    }

    public static boolean getBoolean(Field field, Object owner) throws IllegalAccessException {
        try {
            return Breaker.on(field).getBoolean(owner, field);
        } catch (IllegalArgumentException e) {
            return field.getBoolean(owner);
        }
    }

    public static byte getByte(Field field, Object owner) throws IllegalAccessException {
        try {
            return Breaker.on(field).getByte(owner, field);
        } catch (IllegalArgumentException e) {
            return field.getByte(owner);
        }
    }

    public static char getChar(Field field, Object owner) throws IllegalAccessException {
        try {
            return Breaker.on(field).getChar(owner, field);
        } catch (IllegalArgumentException e) {
            return field.getChar(owner);
        }
    }

    public static short getShort(Field field, Object owner) throws IllegalAccessException {
        try {
            return Breaker.on(field).getShort(owner, field);
        } catch (IllegalArgumentException e) {
            return field.getShort(owner);
        }
    }

    public static int getInt(Field field, Object owner) throws IllegalAccessException {
        try {
            return Breaker.on(field).getInt(owner, field);
        } catch (IllegalArgumentException e) {
            return field.getInt(owner);
        }
    }

    public static long getLong(Field field, Object owner) throws IllegalAccessException {
        try {
            return Breaker.on(field).getLong(owner, field);
        } catch (IllegalArgumentException e) {
            return field.getLong(owner);
        }
    }

    public static float getFloat(Field field, Object owner) throws IllegalAccessException {
        try {
            return Breaker.on(field).getFloat(owner, field);
        } catch (IllegalArgumentException e) {
            return field.getFloat(owner);
        }
    }

    public static double getDouble(Field field, Object owner) throws IllegalAccessException {
        try {
            return Breaker.on(field).getDouble(owner, field);
        } catch (IllegalArgumentException e) {
            return field.getDouble(owner);
        }
    }

    public static void set(Field field, Object owner, Object value) throws IllegalAccessException {
        if (field.getDeclaringClass() == Launch.class && field.getName().equals("blackboard")) {
            rejectBlackboardReplacement();
            return;
        }
        if (Phase.is(field)) {
            Phase.set((Event) owner, (EventPriority) value);
            return;
        }
        try {
            Breaker.on(field).set(owner, field, value);
        } catch (IllegalArgumentException e) {
            if (!field.getType().isPrimitive()
                    || !(value instanceof Number || value instanceof Character || value instanceof Boolean)) {
                throw e;
            }
            field.set(owner, value);
        }
    }

    public static void setBoolean(Field field, Object owner, boolean value) throws IllegalAccessException {
        try {
            Breaker.on(field).setBoolean(owner, field, value);
        } catch (IllegalArgumentException e) {
            field.setBoolean(owner, value);
        }
    }

    public static void setByte(Field field, Object owner, byte value) throws IllegalAccessException {
        try {
            Breaker.on(field).setByte(owner, field, value);
        } catch (IllegalArgumentException e) {
            field.setByte(owner, value);
        }
    }

    public static void setChar(Field field, Object owner, char value) throws IllegalAccessException {
        try {
            Breaker.on(field).setChar(owner, field, value);
        } catch (IllegalArgumentException e) {
            field.setChar(owner, value);
        }
    }

    public static void setShort(Field field, Object owner, short value) throws IllegalAccessException {
        try {
            Breaker.on(field).setShort(owner, field, value);
        } catch (IllegalArgumentException e) {
            field.setShort(owner, value);
        }
    }

    public static void setInt(Field field, Object owner, int value) throws IllegalAccessException {
        try {
            Breaker.on(field).setInt(owner, field, value);
        } catch (IllegalArgumentException e) {
            field.setInt(owner, value);
        }
    }

    public static void setLong(Field field, Object owner, long value) throws IllegalAccessException {
        try {
            Breaker.on(field).setLong(owner, field, value);
        } catch (IllegalArgumentException e) {
            field.setLong(owner, value);
        }
    }

    public static void setFloat(Field field, Object owner, float value) throws IllegalAccessException {
        try {
            Breaker.on(field).setFloat(owner, field, value);
        } catch (IllegalArgumentException e) {
            field.setFloat(owner, value);
        }
    }

    public static void setDouble(Field field, Object owner, double value) throws IllegalAccessException {
        try {
            Breaker.on(field).setDouble(owner, field, value);
        } catch (IllegalArgumentException e) {
            field.setDouble(owner, value);
        }
    }

    public static MethodHandle findSetter(MethodHandles.Lookup lookup, Class<?> owner, String name, Class<?> type)
            throws NoSuchFieldException, IllegalAccessException {
        if (type == EventPriority.class && owner == Event.class && name.equals("phase")) {
            return Phase.SETTER;
        }
        return lookup.findSetter(owner, name, type);
    }

    public static URL[] getURLs(ClassLoader loader) throws MalformedURLException {
        if (loader instanceof URLClassLoader urlClassLoader) {
            return urlClassLoader.getURLs();
        }
        String[] entries = System.getProperty("java.class.path").split(File.pathSeparator);
        URL[] urls = new URL[entries.length];
        for (int i = 0; i < entries.length; i++) {
            urls[i] = new File(entries[i]).toURI().toURL();
        }
        return urls;
    }

    public static URI toURI(URL url) throws URISyntaxException {
        return SourceFiles.file(url);
    }

    public static Object computeIfAbsent(Map<Object, Object> map, Object key, Function<Object, Object> function) {
        if (!(map instanceof HashMap)) {
            return map.computeIfAbsent(key, function);
        }
        Object value = map.get(key);
        if (value == null) {
            value = function.apply(key);
            if (value != null) {
                map.put(key, value);
            }
        }
        return value;
    }

    public static UUID fromString(String uuid) {
        try {
            return UUID.fromString(uuid);
        } catch (IllegalArgumentException e) {
            if ("UUID string too large".equals(e.getMessage())) {
                return oldFromString(uuid);
            }
            throw e;
        }
    }

    public static <V> void addCallback(ListenableFuture<V> future, FutureCallback<? super V> callback) {
        Futures.addCallback(future, callback, MoreExecutors.directExecutor());
    }

    /**
     * A member's srg name turned back into its obfuscated one, for mods that built their own reverse tables from
     * {@code FMLDeobfuscatingRemapper}'s raw maps.
     *
     * @param owner the member's owner, by srg or obfuscated name
     */
    public static String obfuscatedMemberName(String owner, String name, boolean method) {
        FMLDeobfuscatingRemapper remapper = FMLDeobfuscatingRemapper.INSTANCE;
        String obfuscated = remapper.unmapMemberName(remapper.unmap(owner), name, method);
        return obfuscated == null ? name : obfuscated;
    }

    /**
     * CustomSkinLoader's {@code CommonJarInstaller.releaseCommonJar}, which remaps its common jar into the game
     * directory. Bedrock remaps it ahead and indexes the result, so the hook hands that back.
     */
    public static Path customSkinLoaderCommonJar(Path runtimeDirectory, String mappings) {
        for (SourceScan scan : ((GameLoader) Launch.classLoader).index().sources()) {
            Path path = scan.source().path();
            if (path.getFileName().toString().equals("CustomSkinLoader-Common.jar")) {
                return path;
            }
        }
        throw new IllegalStateException("Bedrock didn't index CustomSkinLoader's common jar");
    }

    public static void stop(Thread thread) {
        thread.interrupt();
    }

    public static void ensureClassInitialized(Unsafe unsafe, Class<?> clazz) {
        Breaker.IB.ensureInitialized(clazz);
    }

    private static void rejectBlackboardReplacement() {
        String caller = StackWalker.getInstance()
                .walk(frames -> frames.map(StackWalker.StackFrame::getClassName)
                        .filter(name -> !name.equals(CompatibilityHooks.class.getName()))
                        .findFirst()
                        .orElse("unknown"));
        SourceIndex index = SourceIndex.current();
        SourceScan scan = index == null ? null : index.source(caller.replace('.', '/'));
        if (scan == null) {
            CleanroomLog.compatibility().error("Blocked replacement of Launch.blackboard by {} (unknown mod)", caller);
            return;
        }
        var mods = index.mods().of(scan.source()).stream().map(ModDescriptor::id).toList();
        CleanroomLog.compatibility()
                .error("Blocked replacement of Launch.blackboard by {} (mods {}, source {})", caller, mods,
                        scan.source().path());
    }

    private static UUID oldFromString(String uuid) {
        String[] components = uuid.split("-");
        if (components.length != 5) {
            throw new IllegalArgumentException("Invalid UUID string: " + uuid);
        }
        CleanroomLog.compatibility()
                .error("UUID [{}] is being processed with the approach from Java 8 for compatibility's sake. This "
                                + "UUID is malformed!",
                        uuid);
        for (int i = 0; i < 5; i++) {
            components[i] = "0x" + components[i];
        }
        long mostSigBits = Long.decode(components[0]);
        mostSigBits <<= 16;
        mostSigBits |= Long.decode(components[1]);
        mostSigBits <<= 16;
        mostSigBits |= Long.decode(components[2]);

        long leastSigBits = Long.decode(components[3]);
        leastSigBits <<= 48;
        leastSigBits |= Long.decode(components[4]);

        return new UUID(mostSigBits, leastSigBits);
    }

    /**
     * {@link Event} stores its phase as a byte. Mods that reflect on it expect an {@link EventPriority}, and reset it
     * to null to post an event again.
     */
    private static final class Phase {

        static final VarHandle FIELD;
        static final MethodHandle SETTER;

        static {
            MethodHandles.Lookup lookup = Breaker.IB.trustedLookup();
            try {
                FIELD = lookup.findVarHandle(Event.class, "phase", byte.class);
                SETTER = lookup.findStatic(Phase.class, "set", MethodType.methodType(void.class, Event.class,
                                EventPriority.class));
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }

        // Names only, so a lookup on any other field never loads Event
        static boolean is(Field field) {
            return field.getName().equals("phase")
                    && field.getDeclaringClass().getName().equals("net.minecraftforge.fml.common.eventhandler.Event");
        }

        static void set(Event event, @Nullable EventPriority phase) {
            FIELD.set(event, phase == null ? (byte) 0 : (byte) (phase.ordinal() + 1));
        }

    }

    private static final class Breaker {

        static final ImagineBreaker IB = Index.get();

        static ImagineBreaker on(Field field) {
            if (Modifier.isStatic(field.getModifiers())) {
                IB.ensureInitialized(field.getDeclaringClass());
            }
            return IB;
        }

    }

}
