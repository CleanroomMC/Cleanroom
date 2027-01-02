/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.boot.scala;

import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.Set;

import static java.util.Map.entry;

/**
 * The Scala and akka classes Cleanroom stands in for, by internal name.
 */
public final class ScalaShims {

    private static final String SHIM = "com/cleanroommc/cleanroom/language/scala/shim/";
    public static final Map<String, Shim> SHIMS = Map.ofEntries(entry("scala/actors/threadpool/Arrays", new Shim(
                            "java/util/Arrays", null, true)),
            // Tinkers' Defense declares an unused field of this type
            entry("scala/reflect/internal/Trees$Modifiers", new Shim("java/lang/Object", Set.of(), true)),
            entry("akka/japi/Pair", new Shim(SHIM + "Pair", Set.of("<init> (Ljava/lang/Object;Ljava/lang/Object;)V",
                                    "first ()Ljava/lang/Object;", "second ()Ljava/lang/Object;",
                                    "apply (Ljava/lang/Object;Ljava/lang/Object;)Lakka/japi/Pair;"),
                            true)),
            entry("akka/japi/Predicate", new Shim(SHIM + "Predicate", Set.of("test (Ljava/lang/Object;)Z"), true)),
            entry("akka/japi/Function", new Shim(SHIM + "Function",
                            Set.of("apply (Ljava/lang/Object;)Ljava/lang/Object;"), true)),
            entry("scala/util/Random", new Shim(SHIM + "Random", Set.of("<init> ()V", "<init> (J)V", "<init> (I)V",
                                    "setSeed (J)V", "nextInt ()I", "nextInt (I)I", "nextLong ()J", "nextFloat ()F",
                                    "nextDouble ()D", "nextGaussian ()D", "nextBoolean ()Z", "nextBytes ([B)V"),
                            false)),
            entry("scala/Int", new Shim(SHIM + "Statics", Set.of("MaxValue ()I", "MinValue ()I",
                                    "unbox (Ljava/lang/Object;)I"),
                            false)),
            entry("scala/Console", new Shim(SHIM + "Statics", Set.of("println (Ljava/lang/Object;)V",
                                    "print (Ljava/lang/Object;)V", "out ()Ljava/io/PrintStream;",
                                    "RESET ()Ljava/lang/String;"),
                            false)),
            entry("scala/collection/concurrent/Debug", new Shim(SHIM + "Statics", Set.of("log (Ljava/lang/Object;)Z"),
                            false)),
            entry("scala/Array", new Shim(SHIM + "Statics", Set.of("copy (Ljava/lang/Object;ILjava/lang/Object;II)V",
                                    "emptyIntArray ()[I"),
                            false)),
            entry("scala/NotImplementedError", new Shim(SHIM + "NotImplementedError", Set.of("<init> ()V",
                                    "<init> (Ljava/lang/String;)V"),
                            false)));

    private ScalaShims() { }

    /**
     * Whether the shim of {@code owner} covers a member, so a class that uses more needs the real Scala.
     */
    public static boolean allowsMember(String owner, String name, String descriptor) {
        Set<String> members = SHIMS.get(owner).members();
        return members == null || members.contains(name + ' ' + descriptor);
    }

    /**
     * @param members the members it covers as name, space and descriptor, or null for all
     * @param always  whether it also replaces the class in a jar written in Scala
     */
    public record Shim(String target, @Nullable Set<String> members, boolean always) { }

}
