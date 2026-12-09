/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.bedrock;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeModel;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.MethodTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSigner;
import java.security.CodeSource;
import java.security.SecureClassLoader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import java.util.zip.CRC32C;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Defines the boot libraries and the boot packages with platform loader as the parent.
 * <p>
 * It is the system class loader when {@code -Djava.system.class.loader} names it, and {@code Main} builds it otherwise.
 * A boot class cannot link against a game class.
 * Lookup goes by directory, mapped to its roots on the first lookup, so no bytes are read until a class loads.
 * <p>
 * The built-in app loader defines this package, so it links the JDK alone.
 */
public final class LibraryLoader extends SecureClassLoader {

    public static final String BOOT_LIST = "META-INF/cleanroom/boot.list";

    private static final String BOOTSTRAP = "com.cleanroommc.cleanroom.bedrock.";
    private static final String LWJGLY = "com.cleanroommc.lwjgly.LWJGLYTransformer";

    static {
        registerAsParallelCapable();
    }

    private final ClassLoader builtin;
    private final Map<String, List<Root>> directories = new ConcurrentHashMap<>();
    private final Set<String> packages = ConcurrentHashMap.newKeySet();
    private final Set<String> classes = ConcurrentHashMap.newKeySet();

    private volatile boolean ready;
    private volatile Function<String, String> libraries = _ -> null;
    private volatile BiFunction<String, URL, URL> nativeResources = (_, url) -> url;
    private volatile MethodHandle lwjgly;
    private volatile boolean mergedOpen;
    private LwjglyCache merged;
    private List<Path> classpath = List.of();
    private List<Path> gameClasspath = List.of();
    private String mainClass;

    /**
     * The JVM calls this while it starts, where a failure carries no stack trace, so nothing is read until the first lookup.
     *
     * @param builtin the built-in app loader, which defines this class
     */
    public LibraryLoader(ClassLoader builtin) {
        super("cleanroom-library", getPlatformClassLoader());
        this.builtin = builtin;
    }

    /**
     * @param libraries jars whose every entry is owned
     * @param roots     the Cleanroom jar, or its dev classes and resources directories
     * @param packages  internal names of the packages owned in {@code roots}
     * @param resources exact entry names owned in {@code roots}
     */
    public LibraryLoader(List<Path> libraries, List<Path> roots, Set<String> packages, Set<String> resources)
            throws IOException {
        this(LibraryLoader.class.getClassLoader());
        own(libraries, roots, packages, resources);
        ready = true;
    }

    /**
     * {@code java.class.path}, with each jar's manifest {@code Class-Path} followed one level deep,
     * as launchers use it to shorten command lines on Windows.
     */
    private static List<Path> readClasspath() throws IOException {
        Set<Path> out = new LinkedHashSet<>();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            if (entry.isEmpty()) {
                continue;
            }
            Path path = Path.of(entry).toAbsolutePath().normalize();
            out.add(path);
            if (!Files.isRegularFile(path)) {
                continue;
            }
            try (JarFile jar = open(path)) {
                if (jar == null) {
                    out.remove(path);
                    continue;
                }
                Manifest manifest = jar.getManifest();
                String extra = manifest == null
                        ? null
                        : manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH);
                // A blank path resolves to the jar's own folder
                if (extra != null && !extra.isBlank()) {
                    for (String relative : extra.strip().split("\\s+")) {
                        out.add(Path.of(path.toUri().resolve(relative)).toAbsolutePath().normalize());
                    }
                }
            }
        }
        return new ArrayList<>(out);
    }

    /**
     * @return null when the file isn't a zip, which the JVM leaves out of the classpath too
     */
    private static JarFile open(Path path) throws IOException {
        try {
            return new JarFile(path.toFile(), false);
        } catch (ZipException e) {
            return null;
        }
    }

    /**
     * The class the JVM was started with. Under {@code -jar} the command names the jar, which is also the whole classpath.
     */
    private static String readMainClass() throws IOException {
        String command = System.getProperty("sun.java.command", "");
        String classpath = System.getProperty("java.class.path", "");
        if (!classpath.isEmpty() && command.startsWith(classpath) && Files.isRegularFile(Path.of(classpath))) {
            try (JarFile jar = new JarFile(classpath, false)) {
                Manifest manifest = jar.getManifest();
                String name = manifest == null
                        ? null
                        : manifest.getMainAttributes().getValue(Attributes.Name.MAIN_CLASS);
                return name == null ? null : name.strip();
            }
        }
        int space = command.indexOf(' ');
        return space < 0 ? command : command.substring(0, space);
    }

    /**
     * The jar or directory {@code url} points into, where {@code name} is the entry it names.
     */
    private static Path root(URL url, String name) throws IOException, URISyntaxException {
        if ("jar".equals(url.getProtocol())) {
            return Path.of(((JarURLConnection) url.openConnection()).getJarFileURL().toURI());
        }
        Path path = Path.of(url.toURI());
        for (int i = name.split("/").length; i > 0; i--) {
            path = path.getParent();
        }
        return path;
    }

    private static String directory(String name) {
        int slash = name.lastIndexOf('/');
        return slash < 0 ? "" : name.substring(0, slash);
    }

    /**
     * Answers native lookups from the boot package that indexes natives, which this package can't link against.
     *
     * @param libraries maps a {@link System#loadLibrary} name to an absolute path, or null
     * @param resources maps a resource's name and URL to the URL to hand out
     */
    public void natives(Function<String, String> libraries, BiFunction<String, URL, URL> resources) {
        this.libraries = libraries;
        this.nativeResources = resources;
    }

    /**
     * The whole classpath of the launch.
     */
    public List<Path> classpath() {
        setup();
        return classpath;
    }

    /**
     * The classpath without the boot libraries.
     */
    public List<Path> gameClasspath() {
        setup();
        return gameClasspath;
    }

    /**
     * Whether this loader owns {@code internal}, an internal class name, through its package or as a single boot class.
     */
    public boolean owns(String internal) {
        setup();
        return packages.contains(directory(internal)) || classes.contains(internal);
    }

    /**
     * The JVM requires this of a system class loader before it accepts {@code -javaagent}. The agent's jar becomes an owned library.
     */
    public void appendToClassPathForInstrumentation(String path) {
        setup();
        try {
            own(List.of(Path.of(path).toAbsolutePath().normalize()), List.of(), Set.of(), Set.of());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        setup();
        // The built-in loader keeps this package, but not the legacy module below it, which the game loader defines
        // The JVM loads its main class through the system class loader, and a launcher's wrapper is a class this loader doesn't own
        if (name.startsWith(BOOTSTRAP) && name.indexOf('.', BOOTSTRAP.length()) < 0
                || name.equals(mainClass) && find(name.replace('.', '/').concat(".class")) == null) {
            return builtin.loadClass(name);
        }
        return super.loadClass(name, resolve);
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        String path = name.replace('.', '/').concat(".class");
        Root root = find(path);
        if (root == null) {
            throw new ClassNotFoundException(name);
        }
        byte[] bytes;
        try {
            bytes = Patch.apply(name, root.read(path));
        } catch (IOException e) {
            throw new ClassNotFoundException("Could not read " + name, e);
        }
        if (name.startsWith("org.lwjgl.")) {
            bytes = lwjgly(path.substring(0, path.length() - ".class".length()), bytes);
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            definePackage(name.substring(0, dot), root);
        }
        return defineClass(name, bytes, 0, bytes.length, root.codeSource);
    }

    @Override
    protected URL findResource(String name) {
        Root root = find(name);
        return root == null ? null : nativeResources.apply(name, root.url(name));
    }

    @Override
    protected Enumeration<URL> findResources(String name) {
        setup();
        List<URL> urls = new ArrayList<>();
        for (Root root : directories.getOrDefault(directory(name), List.of())) {
            if (root.has(name)) {
                urls.add(nativeResources.apply(name, root.url(name)));
            }
        }
        return Collections.enumeration(urls);
    }

    @Override
    protected String findLibrary(String libname) {
        return libraries.apply(libname);
    }

    private void definePackage(String pkg, Root root) {
        if (getDefinedPackage(pkg) != null) {
            return;
        }
        Attributes attr = null;
        if (root.jar != null) {
            try {
                Manifest mf = root.jar.getManifest();
                if (mf != null) {
                    attr = mf.getMainAttributes();
                }
            } catch (IOException ignored) { }
        }
        try {
            definePackage(pkg, attr == null ? null : attr.getValue("Specification-Title"),
                    attr == null ? null : attr.getValue("Specification-Version"),
                    attr == null ? null : attr.getValue("Specification-Vendor"),
                    attr == null ? null : attr.getValue("Implementation-Title"),
                    attr == null ? null : attr.getValue("Implementation-Version"),
                    attr == null ? null : attr.getValue("Implementation-Vendor"), null);
        } catch (IllegalArgumentException ignored) {
            // Another thread defined it first
        }
    }

    /**
     * LWJGLY merges LWJGL 2's missing methods into LWJGL 3's classes, so it has to see each one as it is defined.
     */
    private byte[] lwjgly(String internal, byte[] bytes) throws ClassNotFoundException {
        LwjglyCache cache = merged();
        byte[] cached = cache == null ? null : cache.get(internal, bytes);
        if (cached != null) {
            return cached;
        }
        MethodHandle transform = lwjgly;
        if (transform == null) {
            try {
                transform = MethodHandles.publicLookup()
                        .findStatic(loadClass(LWJGLY), "transform", MethodType.methodType(byte[].class, String.class,
                                        byte[].class));
            } catch (ReflectiveOperationException e) {
                throw new ClassNotFoundException("Could not reach " + LWJGLY, e);
            }
            lwjgly = transform;
        }
        byte[] output;
        try {
            output = (byte[]) transform.invokeExact(internal, bytes);
        } catch (Throwable e) {
            throw new ClassNotFoundException("LWJGLY could not merge into " + internal, e);
        }
        if (cache != null) {
            cache.put(internal, bytes, output);
        }
        return output;
    }

    /**
     * In the global cache, {@code ~/.cleanroom/cache/lwjgly} unless {@code cleanroom.cache.root.global} is set. Off
     * with {@code cleanroom.loader.cache=false}.
     */
    private LwjglyCache merged() {
        if (mergedOpen) {
            return merged;
        }
        synchronized (this) {
            if (!mergedOpen) {
                merged = openMerged();
                mergedOpen = true;
            }
            return merged;
        }
    }

    private LwjglyCache openMerged() {
        Root root = find(LWJGLY.replace('.', '/').concat(".class"));
        // A classes folder keeps its size and time when a class in it is compiled again, so nothing would key the cache
        if (root == null
                || Files.isDirectory(root.path())
                || !Boolean.parseBoolean(System.getProperty("cleanroom.loader.cache", "true"))) {
            return null;
        }
        String key;
        try {
            CRC32C crc = new CRC32C();
            crc.update((root.path() + "|" + Files.size(root.path()) + "|"
                    + Files.getLastModifiedTime(root.path())).getBytes(StandardCharsets.UTF_8));
            key = Long.toHexString(crc.getValue());
        } catch (IOException e) {
            return null;
        }
        String global = System.getProperty("cleanroom.cache.root.global");
        Path directory = global != null
                ? Path.of(global, "lwjgly")
                : Path.of(System.getProperty("user.home"), ".cleanroom", "cache", "lwjgly");
        LwjglyCache cache = LwjglyCache.open(directory, key);
        Runtime.getRuntime().addShutdownHook(Thread.ofPlatform().name("cleanroom-boot-lwjgly-cache-0").unstarted(() -> {
                    try {
                        cache.save();
                    } catch (IOException _) {
                        // The next launch merges again
                    }
                }));
        return cache;
    }

    private void setup() {
        // A lookup the JDK makes on this thread while the classpath is read finds nothing
        if (ready || Thread.holdsLock(this)) {
            return;
        }
        synchronized (this) {
            if (ready) {
                return;
            }
            try {
                read();
            } catch (IOException | URISyntaxException e) {
                throw new IllegalStateException("Cleanroom could not read its boot classpath", e);
            }
            ready = true;
        }
    }

    private void read() throws IOException, URISyntaxException {
        URL bootList = builtin.getResource(BOOT_LIST);
        if (bootList == null) {
            throw new IllegalStateException("Cleanroom is missing " + BOOT_LIST + ", so its jar is broken");
        }
        Map<String, Set<String>> lines = new HashMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(bootList.openStream(),
                StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null;) {
                int space = line.indexOf(' ');
                if (space > 0) {
                    lines.computeIfAbsent(line.substring(0, space), _ -> new HashSet<>())
                            .add(line.substring(space + 1).strip());
                }
            }
        }
        Set<String> libraries = lines.getOrDefault("library", Set.of());

        // A library with per-platform jars lists every platform's file name, and the classpath carries one
        Map<String, String> entries = new HashMap<>();
        for (String library : libraries) {
            for (String name : library.split(" ")) {
                entries.put(name, library);
            }
        }

        List<Path> all = readClasspath();
        List<Path> found = new ArrayList<>();
        List<Path> game = new ArrayList<>();
        for (Path path : all) {
            (entries.containsKey(path.getFileName().toString()) ? found : game).add(path);
        }
        Set<String> missing = new HashSet<>(libraries);
        found.forEach(path -> missing.remove(entries.get(path.getFileName().toString())));
        if (!missing.isEmpty()) {
            throw new IllegalStateException("Cleanroom is missing boot libraries from the classpath: " + String.join(
                                    ", ", missing));
        }

        Set<Path> roots = new LinkedHashSet<>();
        roots.add(Path.of(LibraryLoader.class.getProtectionDomain().getCodeSource().getLocation().toURI()));
        roots.add(root(bootList, BOOT_LIST));

        Set<String> classes = lines.getOrDefault("class", Set.of());
        Set<String> resources = new HashSet<>(lines.getOrDefault("resource", Set.of()));
        classes.forEach(name -> resources.add(name + ".class"));
        own(found, new ArrayList<>(roots), lines.getOrDefault("package", Set.of()), resources);
        this.classes.addAll(classes);
        classpath = all;
        gameClasspath = Collections.unmodifiableList(game);
        mainClass = readMainClass();
    }

    private void own(List<Path> libraries, List<Path> roots, Set<String> packages, Set<String> resources)
            throws IOException {
        for (Path path : libraries) {
            Root root = Root.open(path);
            try (Stream<JarEntry> entries = root.jar.versionedStream()) {
                entries.filter(entry -> !entry.isDirectory()).forEach(entry -> {
                    add(directory(entry.getName()), root);
                    if (entry.getName().endsWith(".class")
                            && !entry.getName().endsWith("module-info.class")
                            && !entry.getName().startsWith("META-INF/")) {
                        this.packages.add(directory(entry.getName()));
                    }
                });
            }
        }
        this.packages.addAll(packages);
        for (Path path : roots) {
            Root root = Root.open(path);
            if (root.jar != null) {
                try (Stream<JarEntry> entries = root.jar.stream()) {
                    entries.filter(entry -> !entry.isDirectory())
                            .map(entry -> directory(entry.getName()))
                            .filter(packages::contains)
                            .distinct()
                            .forEach(name -> add(name, root));
                }
            } else {
                packages.stream()
                        .filter(name -> Files.isDirectory(path.resolve(name)))
                        .forEach(name -> add(name, root));
            }
            for (String name : resources) {
                if (root.has(name)) {
                    add(directory(name), root.only(name));
                }
            }
        }
    }

    private Root find(String name) {
        setup();
        for (Root root : directories.getOrDefault(directory(name), List.of())) {
            if (root.has(name)) {
                return root;
            }
        }
        return null;
    }

    private void add(String directory, Root root) {
        List<Root> list = directories.computeIfAbsent(directory, _ -> new CopyOnWriteArrayList<>());
        if (list.isEmpty() || list.getLast() != root) {
            list.add(root);
        }
    }

    /**
     * A jar, opened for the run because its classes load until the game exits, or a directory.
     *
     * @param jar  null for a directory
     * @param only the one entry this root may answer, or null for any
     */
    private record Root(Path path, JarFile jar, CodeSource codeSource, String only) {

        static Root open(Path path) throws IOException {
            JarFile jar = Files.isDirectory(path)
                    ? null
                    : new JarFile(path.toFile(), false, ZipFile.OPEN_READ, Runtime.version());
            return new Root(path, jar, new CodeSource(path.toUri().toURL(), (CodeSigner[]) null), null);
        }

        Root only(String name) {
            return new Root(path, jar, codeSource, name);
        }

        boolean has(String name) {
            if (only != null && !only.equals(name)) {
                return false;
            }
            return jar != null ? jar.getJarEntry(name) != null : Files.isRegularFile(path.resolve(name));
        }

        byte[] read(String name) throws IOException {
            if (jar == null) {
                return Files.readAllBytes(path.resolve(name));
            }
            try (InputStream in = jar.getInputStream(jar.getJarEntry(name))) {
                return in.readAllBytes();
            }
        }

        URL url(String name) {
            try {
                if (jar == null) {
                    return path.resolve(name).toUri().toURL();
                }
                // This constructor quotes the characters an entry name can hold and a URL can't, such as a space, % or #
                String clean = name.startsWith("/") ? name.substring(1) : name;
                String entry = new URI(null, null, "/" + clean, null).getRawPath();
                return URI.create("jar:" + path.toUri() + "!" + entry).toURL();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } catch (URISyntaxException e) {
                throw new IllegalArgumentException(e);
            }
        }

    }

    /**
     * Raises ASM visitors' API level, keeps old visitors' four-argument {@code visitMethodInsn} called,
     * and points {@code ClassWriter.getCommonSuperClass} at {@code Hooks}.
     * Puts back the Guava 21 API that mods built against and Guava has since removed,
     * and lets commons-lang3's {@code FieldUtils} write final fields.
     * Its constants are built on the first define, after the JVM has started.
     */
    private static final class Patch {

        private static final ClassDesc HOOKS = ClassDesc.of("com.cleanroommc.cleanroom.boot.Hooks");
        private static final ClassDesc PREDICATE = ClassDesc.of("com.google.common.base.Predicate");
        private static final ClassDesc LISTENABLE_FUTURE = ClassDesc.of("com.google.common.util.concurrent.ListenableFuture");
        private static final ClassDesc TREE_TRAVERSER = ClassDesc.of("com.google.common.collect.TreeTraverser");
        private static final ClassFile CLASS_FILE = ClassFile.of();

        static byte[] apply(String name, byte[] bytes) {
            if (name.startsWith("org.objectweb.asm.")) {
                bytes = methodInsnApi(bytes);
            }
            return switch (name) {
                case "org.objectweb.asm.ClassVisitor", "org.objectweb.asm.MethodVisitor",
                        "org.objectweb.asm.FieldVisitor" -> {
                    ClassDesc owner = ClassDesc.of(name);
                    yield CLASS_FILE.transformClass(CLASS_FILE.parse(bytes), ClassTransform.transformingMethodBodies(
                                    method -> method.methodName().equalsString(ConstantDescs.INIT_NAME), (code,
                                            element) -> {
                                        if (element instanceof FieldInstruction field
                                                && field.opcode() == Opcode.PUTFIELD
                                                && field.owner().asSymbol().equals(owner)
                                                && field.name().equalsString("api")) {
                                            code.aload(0)
                                                    .invokestatic(HOOKS, "api", MethodTypeDesc.of(ConstantDescs.CD_int,
                                                                    ConstantDescs.CD_int, ConstantDescs.CD_Object));
                                        }
                                        code.with(element);
                                    }));
                }
                case "org.objectweb.asm.ClassWriter" ->
                        CLASS_FILE.transformClass(CLASS_FILE.parse(bytes), ClassTransform.transformingMethodBodies(
                                        method -> method.methodName().equalsString("getCommonSuperClass"),
                                        new CodeTransform() {

                                            @Override
                                            public void atStart(CodeBuilder code) {
                                                Label original = code.newLabel();
                                                code.aload(1)
                                                        .aload(2)
                                                        .invokestatic(HOOKS, "commonSuperClass", MethodTypeDesc.of(
                                                                        ConstantDescs.CD_String,
                                                                        ConstantDescs.CD_String,
                                                                        ConstantDescs.CD_String))
                                                        .dup()
                                                        .ifnull(original)
                                                        .areturn()
                                                        .labelBinding(original)
                                                        .pop();
                                            }

                                            @Override
                                            public void accept(CodeBuilder code, CodeElement element) {
                                                code.with(element);
                                            }

                                        }));
                case "com.google.common.base.CharMatcher" -> charMatcher(bytes);
                case "com.google.common.base.Predicates" ->
                        add(bytes, "assignableFrom", MethodTypeDesc.of(PREDICATE, ConstantDescs.CD_Class),
                                ClassFile.ACC_STATIC, code -> code.aload(0)
                                        .invokestatic(ClassDesc.of(name), "subtypeOf", MethodTypeDesc.of(PREDICATE,
                                                        ConstantDescs.CD_Class))
                                        .areturn());
                case "com.google.common.graph.ValueGraph" ->
                        add(bytes, "edgeValue", MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_Object,
                                        ConstantDescs.CD_Object),
                                0, code -> code.aload(0)
                                        .aload(1)
                                        .aload(2)
                                        .invokestatic(HOOKS, "edgeValue", MethodTypeDesc.of(ConstantDescs.CD_Object,
                                                        ClassDesc.of(name), ConstantDescs.CD_Object,
                                                        ConstantDescs.CD_Object))
                                        .areturn());
                case "com.google.common.util.concurrent.Futures$FutureCombiner" -> {
                    byte[] call = add(bytes, "call", ClassDesc.of("java.util.concurrent.Callable"), name);
                    yield add(call, "callAsync", ClassDesc.of("com.google.common.util.concurrent.AsyncCallable"), name);
                }
                case "com.google.common.io.Files" ->
                        add(bytes, "fileTreeTraverser", MethodTypeDesc.of(TREE_TRAVERSER), ClassFile.ACC_STATIC,
                                code -> code.invokestatic(HOOKS, "fileTreeTraverser", MethodTypeDesc.of(TREE_TRAVERSER))
                                        .areturn());
                case "org.apache.commons.lang3.reflect.FieldUtils" -> fieldUtils(bytes);
                default -> bytes;
            };
        }

        private static byte[] methodInsnApi(byte[] bytes) {
            ClassModel model = CLASS_FILE.parse(bytes);
            if (model.methods().stream().noneMatch(method -> method.methodName().equalsString("visitMethodInsn"))) {
                return bytes;
            }
            return CLASS_FILE.transformClass(model, ClassTransform.transformingMethodBodies(
                            method -> method.methodName().equalsString("visitMethodInsn"), (code, element) -> {
                                code.with(element);
                                if (element instanceof FieldInstruction field
                                        && field.opcode() == Opcode.GETFIELD
                                        && field.name().equalsString("api")) {
                                    code.aload(0)
                                            .invokestatic(HOOKS, "methodInsnApi", MethodTypeDesc.of(
                                                            ConstantDescs.CD_int, ConstantDescs.CD_int,
                                                            ConstantDescs.CD_Object));
                                }
                            }));
        }

        /**
         * Guava 26 replaced each {@code CharMatcher} constant with a method of the same name in lower camel case.
         */
        private static byte[] charMatcher(byte[] bytes) {
            ClassDesc owner = ClassDesc.of("com.google.common.base.CharMatcher");
            List<String> constants = List.of("ANY", "NONE", "WHITESPACE", "BREAKING_WHITESPACE", "ASCII", "DIGIT",
                    "JAVA_DIGIT", "JAVA_LETTER", "JAVA_LETTER_OR_DIGIT", "JAVA_UPPER_CASE", "JAVA_LOWER_CASE",
                    "JAVA_ISO_CONTROL", "INVISIBLE", "SINGLE_WIDTH");
            return CLASS_FILE.transformClass(CLASS_FILE.parse(bytes),
                    ClassTransform.endHandler(clazz -> {
                        for (String constant : constants) {
                            clazz.withField(constant, owner,
                                    ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC | ClassFile.ACC_FINAL);
                        }
                        clazz.withMethodBody(ConstantDescs.CLASS_INIT_NAME, ConstantDescs.MTD_void,
                                ClassFile.ACC_STATIC,
                                code -> {
                                    for (String constant : constants) {
                                        code.invokestatic(owner, lowerCamel(constant), MethodTypeDesc.of(owner))
                                                .putstatic(owner, constant, owner);
                                    }
                                    code.return_();
                                });
                    }));
        }

        private static String lowerCamel(String constant) {
            StringBuilder name = new StringBuilder(constant.length());
            boolean upper = false;
            for (int i = 0; i < constant.length(); i++) {
                char c = constant.charAt(i);
                if (c == '_') {
                    upper = true;
                } else {
                    name.append(upper ? c : Character.toLowerCase(c));
                    upper = false;
                }
            }
            return name.toString();
        }

        /**
         * {@code FutureCombiner}'s one-argument {@code call} and {@code callAsync}, which ran on a direct executor.
         */
        private static byte[] add(byte[] bytes, String method, ClassDesc callable, String owner) {
            MethodTypeDesc withExecutor = MethodTypeDesc.of(LISTENABLE_FUTURE, callable,
                    ClassDesc.of("java.util.concurrent.Executor"));
            return add(bytes, method, MethodTypeDesc.of(LISTENABLE_FUTURE, callable), 0,
                    code -> code.aload(0)
                            .aload(1)
                            .invokestatic(ClassDesc.of("com.google.common.util.concurrent.MoreExecutors"),
                                    "directExecutor",
                                    MethodTypeDesc.of(ClassDesc.of("java.util.concurrent.Executor")))
                            .invokevirtual(ClassDesc.of(owner), method, withExecutor)
                            .areturn());
        }

        private static byte[] add(byte[] bytes, String method, MethodTypeDesc type, int flags,
                Consumer<CodeBuilder> body) {
            return CLASS_FILE.transformClass(CLASS_FILE.parse(bytes),
                    ClassTransform.endHandler(clazz -> clazz.withMethodBody(method, type, ClassFile.ACC_PUBLIC | flags,
                            body)));
        }

        /**
         * Java 12 hid {@code Field.modifiers}, so {@code removeFinalModifier} throws there.
         * It returns instead, and the field writes go through {@code Hooks.set}, which can write final fields.
         */
        private static byte[] fieldUtils(byte[] bytes) {
            ClassDesc field = ClassDesc.of("java.lang.reflect.Field");
            MethodTypeDesc set = MethodTypeDesc.of(ConstantDescs.CD_void, field, ConstantDescs.CD_Object,
                    ConstantDescs.CD_Object);
            return CLASS_FILE.transformClass(CLASS_FILE.parse(bytes), (clazz, element) -> {
                if (element instanceof MethodModel method
                        && method.methodName().equalsString("removeFinalModifier")
                        && method.methodTypeSymbol().parameterCount() == 2) {
                    clazz.transformMethod(method, (builder, methodElement) -> {
                        if (methodElement instanceof CodeModel) {
                            builder.withCode(CodeBuilder::return_);
                        } else {
                            builder.with(methodElement);
                        }
                    });
                } else if (element instanceof MethodModel method) {
                    clazz.transformMethod(method, MethodTransform.transformingCode((code, codeElement) -> {
                                if (codeElement instanceof InvokeInstruction invoke
                                        && invoke.opcode() == Opcode.INVOKEVIRTUAL
                                        && invoke.owner().asSymbol().equals(field)
                                        && invoke.name().equalsString("set")) {
                                    code.invokestatic(HOOKS, "set", set);
                                } else {
                                    code.with(codeElement);
                                }
                            }));
                } else {
                    clazz.with(element);
                }
            });
        }

    }

}
