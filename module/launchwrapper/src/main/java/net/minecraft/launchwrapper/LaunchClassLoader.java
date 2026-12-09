package net.minecraft.launchwrapper;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.security.CodeSource;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.jar.Manifest;

/**
 * LaunchWrapper's class loader, kept for the methods mods call and the fields they reflect.
 * <p>
 * Cleanroom's game loader is its only working subclass. It holds no URLs of its own.
 * Use the public exclusion methods. The reflected exclusion sets are live views of the game loader's exclusions, whose
 * adds and removes follow its rules, and the class cache only accepts classes the game loader defined.
 * <p>
 * Code compiled against LaunchWrapper or Foundation breaks at link time in three ways:
 * <ul>
 * <li>The class is abstract, so {@code new LaunchClassLoader(...)} throws {@link InstantiationError}.</li>
 * <li>Foundation's {@code LaunchClassLoader(ClassLoader)} constructor is gone, so a subclass calling it throws
 * {@link NoSuchMethodError}.</li>
 * <li>A subclass inherits none of the game loader's behaviour, so calling an abstract method on it, such as
 * {@link #getSources}, throws {@link AbstractMethodError}.</li>
 * </ul>
 */
@SuppressWarnings("unused")
public abstract class LaunchClassLoader extends URLClassLoader {

    private final List<IClassTransformer> transformers = new ArrayList<>();
    private final Set<String> classLoaderExceptions = new ExclusionSet(false);
    private final Set<String> transformerExceptions = new ExclusionSet(true);
    private final Map<Package, Manifest> packageManifests = new ConcurrentHashMap<>();
    private final Map<String, Class<?>> cachedClasses = new ClassCache();
    private final Set<String> invalidClasses = ConcurrentHashMap.newKeySet();
    private final Map<String, byte[]> resourceCache = new ResourceCache();
    private final Set<String> negativeResourceCache = ConcurrentHashMap.newKeySet();
    private final ClassLoader parent;

    private IClassNameTransformer renameTransformer;

    static {
        registerAsParallelCapable();
    }

    protected LaunchClassLoader(String name, ClassLoader parent) {
        super(name, new URL[0], parent);
        this.parent = parent;
    }

    /**
     * LaunchWrapper's constructor, for mods that subclass this loader. The URLs are ignored.
     */
    protected LaunchClassLoader(URL[] sources) {
        this(null, LaunchClassLoader.class.getClassLoader());
        LogWrapper.warning("%s extends LaunchClassLoader, which only Cleanroom's game loader implements. Calls to LaunchClassLoader's methods on it will fail.", getClass().getName());
    }

    public abstract void registerTransformer(String transformerClassName);

    public abstract List<IClassTransformer> getTransformers();

    /**
     * Classes whose names start with {@code toExclude} skip the byte stage, which holds legacy transformers and Mixin.
     */
    public abstract void addTransformerExclusion(String toExclude);

    /**
     * Classes whose names start with {@code toExclude} are defined by a parent of this loader and never transformed.
     * They can't link a game class.
     */
    public abstract void addClassLoaderExclusion(String toExclude);

    /**
     * The transformer exclusion prefixes, each once.
     */
    protected abstract List<String> transformerExclusions();

    /**
     * The class loader exclusion prefixes, each once.
     */
    protected abstract List<String> classLoaderExclusions();

    /**
     * @param owner the class that adds it
     */
    protected abstract void addTransformerExclusion(String toExclude, String owner);

    /**
     * @param owner the class that adds it
     */
    protected abstract void addClassLoaderExclusion(String toExclude, String owner);

    /**
     * @param owner the class that removes it
     * @return whether an exclusion was removed
     */
    protected abstract boolean removeTransformerExclusion(String toRemove, String owner);

    /**
     * @param owner the class that removes it
     * @return whether an exclusion was removed
     */
    protected abstract boolean removeClassLoaderExclusion(String toRemove, String owner);

    /**
     * @return the class's untransformed bytes, or null when no source holds it or it is a JDK class, as LaunchWrapper
     *         returned
     */
    public abstract byte[] getClassBytes(String name) throws IOException;

    /**
     * As {@link #getClassBytes}, JDK classes included.
     */
    public abstract byte[] getAnyClassBytes(String name) throws IOException;

    public abstract List<URL> getSources();

    public abstract boolean isClassLoaded(String name);

    public abstract boolean isClassExist(String name);

    public abstract String transformName(String name);

    public abstract String untransformName(String name);

    public abstract byte[] runTransformers(String name, String transformedName, byte[] basicClass);

    @Override
    public abstract Class<?> findClass(String name) throws ClassNotFoundException;

    /**
     * A URL a source already holds is a no-op. Any other is refused, because the class index is frozen.
     */
    @Override
    public abstract void addURL(URL url);

    public Class<?> defineClass(String name, byte[] bytes) {
        return defineClass(name, bytes, 0, bytes.length, (CodeSource) null);
    }

    public Class<?> defineClass(String name, byte[] bytes, CodeSource codeSource) {
        return defineClass(name, bytes, 0, bytes.length, codeSource);
    }

    /**
     * No-op.
     */
    public void clearNegativeEntries(Set<String> entriesToClear) { }

    /**
     * Publishes generated class bytes by binary name. Scanned sources keep precedence.
     */
    public abstract void registerGeneratedClasses(Map<String, byte[]> classes);

    /**
     * {@code resourceCache} as mods reflect it, always empty. LaunchWrapper served classes from it, so mods put bytes in
     * it to define classes that have no source, and each put publishes them as generated classes. It is no
     * {@link ConcurrentHashMap}, which VintageFix would swap for its own map.
     */
    private final class ResourceCache extends AbstractMap<String, byte[]> {

        @Override
        public Set<Entry<String, byte[]>> entrySet() {
            return Collections.emptySet();
        }

        @Override
        public byte[] put(String name, byte[] bytes) {
            if (name != null && bytes != null) {
                registerGeneratedClasses(Map.of(name, bytes));
            }
            return null;
        }

    }

    /**
     * {@code cachedClasses} as mods reflect it, always empty. A put of a class this loader defined is a no-op, because
     * the loader already finds it.
     */
    private final class ClassCache extends AbstractMap<String, Class<?>> {

        @Override
        public Set<Entry<String, Class<?>>> entrySet() {
            return Collections.emptySet();
        }

        @Override
        public Class<?> put(String name, Class<?> type) {
            if (type.getClassLoader() != LaunchClassLoader.this) {
                throw new UnsupportedOperationException(name + " is defined by " + type.getClassLoader() + ", not the game loader");
            }
            return null;
        }

    }

    /**
     * {@code transformerExceptions} or {@code classLoaderExceptions} as mods reflect them. Each add and remove is owned
     * by the first caller outside this class and the JDK.
     */
    private final class ExclusionSet extends AbstractSet<String> {

        private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

        private final boolean transformer;

        ExclusionSet(boolean transformer) {
            this.transformer = transformer;
        }

        private static String caller() {
            return WALKER.walk(frames -> frames.map(StackWalker.StackFrame::getDeclaringClass)
                .filter(type -> type.getNestHost() != LaunchClassLoader.class && type.getModule() != Object.class.getModule())
                .findFirst()
                .map(Class::getName)
                .orElse(LaunchClassLoader.class.getName()));
        }

        private List<String> prefixes() {
            return transformer ? transformerExclusions() : classLoaderExclusions();
        }

        @Override
        public Iterator<String> iterator() {
            Iterator<String> prefixes = prefixes().iterator();
            return new Iterator<>() {

                private String last;

                @Override
                public boolean hasNext() {
                    return prefixes.hasNext();
                }

                @Override
                public String next() {
                    return last = prefixes.next();
                }

                @Override
                public void remove() {
                    if (last == null) {
                        throw new IllegalStateException();
                    }
                    ExclusionSet.this.remove(last);
                    last = null;
                }

            };
        }

        @Override
        public int size() {
            return prefixes().size();
        }

        @Override
        public boolean contains(Object prefix) {
            return prefixes().contains(prefix);
        }

        @Override
        public boolean add(String prefix) {
            if (contains(prefix)) {
                return false;
            }
            if (transformer) {
                addTransformerExclusion(prefix, caller());
            } else {
                addClassLoaderExclusion(prefix, caller());
            }
            return true;
        }

        @Override
        public boolean remove(Object prefix) {
            if (!(prefix instanceof String name)) {
                return false;
            }
            return transformer ? removeTransformerExclusion(name, caller()) : removeClassLoaderExclusion(name, caller());
        }

    }

}
