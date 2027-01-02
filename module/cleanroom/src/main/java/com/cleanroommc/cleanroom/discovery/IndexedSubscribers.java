/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.discovery;

import com.cleanroommc.cleanroom.boot.GameLoader;
import com.cleanroommc.cleanroom.boot.bedrock.ClassInfo;
import com.cleanroommc.cleanroom.boot.bedrock.CodeIndex;
import com.cleanroommc.cleanroom.boot.bedrock.IndexPart;
import com.cleanroommc.cleanroom.boot.bedrock.SourceIndex;
import com.cleanroommc.cleanroom.boot.bedrock.SourceScan;
import com.cleanroommc.cleanroom.event.EventSubscription;
import com.cleanroommc.cleanroom.event.internal.Subscribers;
import com.cleanroommc.cleanroom.mod.ModLoading;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.HideFromUserdev;

import org.jspecify.annotations.Nullable;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.LoaderException;
import net.minecraftforge.fml.common.ModContainer;
import net.minecraftforge.fml.common.discovery.ASMDataTable;
import net.minecraftforge.fml.common.eventhandler.Event;
import net.minecraftforge.fml.common.eventhandler.IGenericEvent;
import net.minecraftforge.fml.relauncher.Side;

import java.lang.classfile.ClassFile;
import java.lang.classfile.MethodSignature;
import java.lang.classfile.Signature;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Registers the static listeners mod discovery finds, Forge's {@code @SubscribeEvent} and Cleanroom's
 * {@code @Event.Subscribe} alike, from the code index with no reflective scan of each class's methods. Methods bind by name and descriptor. A class the index can't describe
 * exactly is scanned by reflection.
 */
@HideFromUserdev
public final class IndexedSubscribers {

    private static final String SUBSCRIBE = "Lnet/minecraftforge/fml/common/eventhandler/SubscribeEvent;";
    private static final String NATIVE_SUBSCRIBE = "Lcom/cleanroommc/cleanroom/event/Event$Subscribe;";

    private static final String SUBSCRIBER = "Lnet/minecraftforge/fml/common/Mod$EventBusSubscriber;";
    private static final String MOD = "Lnet/minecraftforge/fml/common/Mod;";
    private static final String SIDE_ONLY = "Lnet/minecraftforge/fml/relauncher/SideOnly;";
    private static final Set<IndexPart> PARTS = EnumSet.of(IndexPart.MEMBERS, IndexPart.ANNOTATIONS,
            IndexPart.SIGNATURES);

    private IndexedSubscribers() { }

    /**
     * Registers both kinds of static listener in a Forge mod's {@code @EventBusSubscriber} classes.
     */
    public static void inject(ModContainer mod, Side side) {
        CodeIndex code = code(mod);
        if (code == null) {
            return;
        }
        List<Owner> owners = null;
        for (String name : code.annotated(SUBSCRIBER)) {
            ClassInfo type = code.info(name);
            ClassInfo.Annotation subscriber = classAnnotation(name, type, SUBSCRIBER);
            if (subscriber == null || !onSide(subscriber, side)) {
                continue;
            }
            String className = name.replace('/', '.');
            String modid = (String) subscriber.values().get("modid");
            if (modid == null || modid.isEmpty()) {
                if (owners == null) {
                    owners = owners(code);
                }
                modid = owner(owners, className);
                if (modid == null) {
                    CleanroomLog.events()
                            .warn("Could not determine owning mod for @EventBusSubscriber on {} for mod {}", className,
                                    mod.getModId());
                    continue;
                }
            }
            if (!mod.getModId().equals(modid)) {
                continue;
            }
            try {
                register(mod, Class.forName(className, false, ModLoading.classLoader()),
                        code.parts().containsAll(PARTS) ? type : null, true);
            } catch (Throwable e) {
                CleanroomLog.events()
                        .error("An error occurred trying to load an EventBusSubscriber {} for modid {}", className,
                                mod.getModId(), e);
                throw new LoaderException(e);
            }
        }
    }

    /**
     * Registers the static {@link com.cleanroommc.cleanroom.event.Event.Subscribe} methods of a Cleanroom mod's classes under the mod, skipping classes
     * marked {@code @SideOnly} for the other side.
     */
    public static void discover(ModContainer mod, ClassLoader loader, Side side) {
        CodeIndex code = code(mod);
        if (code == null || !code.parts().containsAll(PARTS)) {
            return;
        }
        for (String name : code.annotated(NATIVE_SUBSCRIBE)) {
            ClassInfo type = code.info(name);
            if (type == null || !staticSubscriber(type) || !loadsOn(type, side)) {
                continue;
            }
            String className = name.replace('/', '.');
            try {
                register(mod, Class.forName(className, false, loader), type, false);
            } catch (ReflectiveOperationException | LinkageError e) {
                throw new LoaderException("Could not register the listeners of " + className + " for mod '"
                                + mod.getModId() + "'",
                        e);
            }
        }
    }

    static boolean staticSubscriber(ClassInfo type) {
        for (ClassInfo.Member method : type.methods()) {
            if ((method.access() & ClassFile.ACC_STATIC) != 0 && method.annotation(NATIVE_SUBSCRIBE) != null) {
                return true;
            }
        }
        return false;
    }

    static boolean loadsOn(ClassInfo type, Side side) {
        ClassInfo.Annotation sideOnly = type.annotation(SIDE_ONLY);
        String only = sideOnly == null ? null : sideOnly.constant("value");
        return only == null || only.equals(side.name());
    }

    /**
     * The static listener methods of {@code target}, of both kinds.
     *
     * @return null when the class needs the reflective path, because a listener the index names is gone or doesn't
     *         resolve as recorded
     */
    static @Nullable List<Subscribers.Indexed> read(MethodHandles.Lookup lookup, Class<?> target, ClassInfo type) {
        List<Subscribers.Indexed> out = new ArrayList<>();
        try {
            for (ClassInfo.Member method : type.methods()) {
                if ((method.access() & (ClassFile.ACC_STATIC | ClassFile.ACC_SYNTHETIC)) != ClassFile.ACC_STATIC) {
                    continue;
                }
                ClassInfo.Annotation subscribe = method.annotation(NATIVE_SUBSCRIBE);
                if (subscribe != null
                        && !add(out, lookup, target, method, subscribe, com.cleanroommc.cleanroom.event.Event.class)) {
                    return null;
                }
                // Forge never registers a private method
                subscribe = (method.access() & ClassFile.ACC_PRIVATE) != 0 ? null : method.annotation(SUBSCRIBE);
                if (subscribe != null && !add(out, lookup, target, method, subscribe, Event.class)) {
                    return null;
                }
            }
        } catch (ReflectiveOperationException | TypeNotPresentException
        // A generic signature that doesn't parse
        | IllegalArgumentException | LinkageError e) {
            // @Optional.Method strips methods after the index read them
            return null;
        }
        // The reflective scan's order, since events.json ordinals count in this order
        out.sort(Comparator.comparing(Subscribers.Indexed::name).thenComparing(Subscribers.Indexed::descriptor));
        return out;
    }

    private static List<Subscribers.Indexed> of(List<Subscribers.Indexed> methods, String annotation) {
        return methods.stream().filter(method -> method.annotation().descriptor().equals(annotation)).toList();
    }

    private static @Nullable CodeIndex code(ModContainer mod) {
        SourceIndex index = SourceIndex.current();
        java.io.File source = mod.getSource();
        SourceScan scan = index == null || source == null ? null : index.source(source.toPath());
        return scan == null ? null : scan.code();
    }

    /**
     * @return false when {@code method} doesn't take a single {@code event}, or its generic argument isn't a plain class
     */
    private static boolean add(List<Subscribers.Indexed> out, MethodHandles.Lookup lookup, Class<?> target,
            ClassInfo.Member method, ClassInfo.Annotation subscribe, Class<?> event)
            throws ReflectiveOperationException {
        ClassLoader loader = target.getClassLoader();
        MethodType type = MethodType.fromMethodDescriptorString(method.descriptor(), loader);
        if (type.parameterCount() != 1 || !event.isAssignableFrom(type.parameterType(0))) {
            return false;
        }
        Class<?> generic = null;
        if (IGenericEvent.class.isAssignableFrom(type.parameterType(0))) {
            Signature.ClassTypeSig parameter = parameter(method);
            if (parameter != null && (!parameter.typeArgs().isEmpty() || parameter.outerType().isPresent())) {
                String argument = argument(parameter);
                if (argument == null) {
                    return false;
                }
                generic = Class.forName(argument.replace('/', '.'), false, loader);
            }
        }
        out.add(new Subscribers.Indexed(method.name(), method.descriptor(), lookup.findStatic(target, method.name(),
                        type),
                subscribe, generic));
        return true;
    }

    /**
     * @param type  null when the index left out parts that name the listeners
     * @param forge whether the class's {@code @SubscribeEvent} methods register too
     */
    private static void register(ModContainer mod, Class<?> target, @Nullable ClassInfo type, boolean forge)
            throws IllegalAccessException {
        MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(target, MethodHandles.lookup());
        // A mixin or coremod may have added or removed listeners, which only the loaded class shows
        List<Subscribers.Indexed> methods = type == null
                || target.getClassLoader() instanceof GameLoader loader && loader.rewritten(type.internalName())
                ? null
                : read(lookup, target, type);
        if (methods == null) {
            if (forge) {
                MinecraftForge.EVENT_BUS.register(target);
            }
            EventSubscription.Group.registerDiscovered(mod, target, space -> Subscribers.scan(space, lookup, target,
                            mod));
            return;
        }
        if (forge) {
            MinecraftForge.EVENT_BUS.registerIndexed(lookup, target, of(methods, SUBSCRIBE));
        }
        List<Subscribers.Indexed> own = of(methods, NATIVE_SUBSCRIBE);
        if (!own.isEmpty()) {
            EventSubscription.Group.registerDiscovered(mod, target, space -> Subscribers.indexed(space, lookup, target,
                            own, mod));
        }
    }

    private static Signature.@Nullable ClassTypeSig parameter(ClassInfo.Member method) {
        return method.signature() != null
                && MethodSignature.parseFrom(method.signature()).arguments().getFirst() instanceof
                        Signature.ClassTypeSig parameter
                ? parameter
                : null;
    }

    /**
     * The first type argument when it is a plain class, the only kind that can equal an event's generic type, since
     * Forge's filter compares by identity.
     */
    private static @Nullable String argument(Signature.ClassTypeSig parameter) {
        return parameter.outerType().isEmpty()
                && parameter.typeArgs().getFirst() instanceof Signature.TypeArg.Bounded bounded
                && bounded.wildcardIndicator() == Signature.TypeArg.Bounded.WildcardIndicator.NONE
                && bounded.boundType() instanceof Signature.ClassTypeSig type
                && type.typeArgs().isEmpty()
                && type.outerType().isEmpty()
                ? type.className()
                : null;
    }

    /**
     * The annotation on a class Forge's discovery would have read.
     */
    private static ClassInfo.@Nullable Annotation classAnnotation(String name, @Nullable ClassInfo type,
            String descriptor) {
        return type == null || !ForgeAnnotations.recorded(name) ? null : type.annotation(descriptor);
    }

    private static boolean onSide(ClassInfo.Annotation subscriber, Side side) {
        if (!(subscriber.values().get("value") instanceof List<?> sides)) {
            return true;
        }
        for (Object value : sides) {
            if (value instanceof ClassInfo.EnumValue constant && constant.name().equals(side.name())) {
                return true;
            }
        }
        return false;
    }

    private static List<Owner> owners(CodeIndex code) {
        List<Owner> out = new ArrayList<>();
        for (String name : code.annotated(MOD)) {
            ClassInfo.Annotation mod = classAnnotation(name, code.info(name), MOD);
            if (mod != null) {
                out.add(new Owner(name.replace('/', '.'), (String) mod.values().get("modid")));
            }
        }
        return out;
    }

    /**
     * {@link ASMDataTable#getOwnerModID}: the only {@code @Mod} in the source, or the first whose class name prefixes
     * the subscriber's.
     */
    private static @Nullable String owner(List<Owner> owners, String className) {
        if (owners.size() == 1) {
            return owners.getFirst().modid();
        }
        for (Owner owner : owners) {
            if (className.startsWith(owner.className())) {
                return owner.modid();
            }
        }
        return null;
    }

    private record Owner(String className, @Nullable String modid) { }

}
