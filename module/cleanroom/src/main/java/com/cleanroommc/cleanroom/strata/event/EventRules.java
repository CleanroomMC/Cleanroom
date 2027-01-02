/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata.event;

import com.cleanroommc.cleanroom.event.Event.Concurrent;
import com.cleanroommc.cleanroom.event.Event.Priority;
import com.cleanroommc.cleanroom.event.internal.Entry;
import com.cleanroommc.cleanroom.event.internal.ForgeCompiler;
import com.cleanroommc.cleanroom.event.internal.Space;
import com.cleanroommc.cleanroom.event.internal.Subscribers;
import com.cleanroommc.cleanroom.strata.dialect.JsonDialect;
import com.cleanroommc.cleanroom.strata.source.StratumProviders;
import com.cleanroommc.cleanroom.util.CleanroomLog;
import com.cleanroommc.cleanroom.util.FileSchema;
import com.cleanroommc.vectra.api.bimap.objs.Obj2ByteBiMap;
import com.cleanroommc.vectra.api.map.objs.Obj2IntMap;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjCursor;
import com.cleanroommc.vectra.api.map.objs.Obj2ObjMap;
import com.cleanroommc.vectra.api.set.objs.ObjSet;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonSyntaxException;
import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.eventhandler.Event;
import net.minecraftforge.fml.common.eventhandler.EventPriority;
import net.minecraftforge.fml.common.eventhandler.IEventListener;
import net.minecraftforge.fml.common.eventhandler.IGenericEvent;
import net.minecraftforge.fml.common.eventhandler.ListenerList;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Launch-time rules for legacy and native listeners. Disables and priorities apply at registration. Orders and event
 * disables apply when a route compiles, except rules for one generic type, which apply per post.
 */
public final class EventRules {

    private static final String FILE = "events.json";
    private static final FileSchema SCHEMA = FileSchema.FIRST;
    private static final Obj2ByteBiMap<String> PRIORITIES = Obj2ByteBiMap.<String>builder(6)
            .put("HIGHEST", Priority.HIGHEST)
            .put("HIGH", Priority.HIGH)
            .put("NORMAL", Priority.NORMAL)
            .put("LOW", Priority.LOW)
            .put("LOWEST", Priority.LOWEST)
            .put("MONITOR", Priority.MONITOR)
            .build();
    private static final ObjSet<String> BUILTIN = ObjSet.of("minecraft", "forge", "fml", "cleanroom");
    private static final ScopedValue<Subscriber> INSTALLING = ScopedValue.newInstance();
    private static final Post DEFAULT = new Post(null);
    private static final Dispatch DEFAULT_DISPATCH = new Dispatch();
    private static final EventRules EMPTY = new EventRules(Obj2ObjMap.of(), Obj2ObjMap.of());

    private static volatile EventRules current = EMPTY;
    private static volatile @Nullable EventRules variants;

    private final Obj2ObjMap<String, List<Rule>> changes;
    private final Obj2ObjMap<EventKey, Post> posts;
    private final ObjSet<String> orderedMods = ObjSet.create();
    private final Obj2ObjMap<String, Obj2IntMap<String>> ordinals = Obj2ObjMap.create();
    // Weak identity keys, a legacy handler, a wrapper a custom list registered, or a native entry's listener
    private final Obj2ObjMap<Object, Subscriber> subscribers;
    private final Obj2ObjMap<String, Dispatch> dispatch = Obj2ObjMap.create();
    private final ClassValue<Dispatch> dispatchByClass = new ClassValue<>() {

        @Override
        protected Dispatch computeValue(Class<?> type) {
            return dispatch.getOrDefault(type.getName(), DEFAULT_DISPATCH);
        }

    };

    private EventRules(Obj2ObjMap<String, List<Rule>> changes, Obj2ObjMap<EventKey, Post> posts) {
        this.changes = changes;
        this.posts = posts;
        posts.forEach((key, post) -> {
            Dispatch rules = dispatch.computeIfAbsent(key.event, _ -> new Dispatch());
            if (key.generic == null) {
                rules.base = post;
            } else {
                rules.variants.put(key.generic, post);
            }
            post.order.forEach(rule -> orderedMods.add(rule.selector.mod));
        });
        Stream.concat(changes.valueStream().flatMap(List::stream),
                posts.valueStream().flatMap(post -> post.order.stream()))
                .forEach(rule -> {
                    Selector selector = rule.selector;
                    if (selector.ordinal >= 0) {
                        ordinals.computeIfAbsent(selector.mod, _ -> Obj2IntMap.concurrent())
                                .putIfAbsent(selector.owner, 0);
                    }
                });
        subscribers = orderedMods.isEmpty() ? Obj2ObjMap.of() : Obj2ObjMap.concurrentWeakIdentity();
    }

    public static void load(Path gameDir) {
        Path file = gameDir.resolve(StratumProviders.PACKS_DIR).resolve(FILE);
        EventRules rules;
        try {
            rules = read(Files.readAllBytes(file));
        } catch (NoSuchFileException _) {
            rules = EMPTY;
        } catch (IOException | JsonParseException | IllegalArgumentException | IllegalStateException e) {
            CleanroomLog.strata().warn("Ignoring malformed {}: {}", file, e.getMessage());
            rules = EMPTY;
        }
        current = rules;
        variants = rules.dispatch.valueStream().anyMatch(dispatch -> !dispatch.variants.isEmpty()) ? rules : null;
        Space.invalidateAll();
    }

    public static @Nullable Registration registration(Class<?> event, Object target, Method method, String mod) {
        // Generic signature is slow to read, and only order rules match by it
        Type parameter = current.orderedMods.contains(mod) && IGenericEvent.class.isAssignableFrom(event)
                ? method.getGenericParameterTypes()[0]
                : null;
        return registration(event, target, method.getDeclaringClass().getName(), method.getName(),
                parameter instanceof ParameterizedType type ? type.getActualTypeArguments()[0] : null, mod);
    }

    /**
     * {@link #registration(Class, Object, Method, String)} for a method the code index named.
     *
     * @param generic the type argument of the method's generic event parameter, or null when it has none
     */
    public static @Nullable Registration registration(Class<?> event, Object target, String declaring, String method,
            @Nullable Type generic, String mod) {
        return registration(event, generic, mod, null, Subscribers.typeOf(target).getName(), declaring, method, null);
    }

    /**
     * The rules for a listener, before its entry exists.
     *
     * @param generic  the type a generic Forge event must carry, or null for every post
     * @param kind     null for a legacy listener
     * @param target   the class that registered the listener
     * @param declared the class declaring the listener method, or null when only a lambda body is known
     * @param method   the listener method, or null when only a lambda body is known
     * @param name     the name the listener was given, or null
     */
    public static @Nullable Registration registration(Class<?> event, @Nullable Type generic, String mod,
            Entry.@Nullable Kind kind, String target, @Nullable String declared, @Nullable String method,
            @Nullable String name) {
        EventRules rules = current;
        if (!rules.names(mod)) {
            return null;
        }
        String type = rules.orderedMods.contains(mod) && generic != null
                ? generic.getTypeName().replace(" ", "")
                : null;
        return rules.registration(event, target, declared, method, name, type, mod, kind);
    }

    /**
     * Whether any rule names {@code mod}, so its listeners need naming before they register.
     */
    public static boolean covers(String mod) {
        return current.names(mod);
    }

    /**
     * What order rules match the listener being installed by, while {@link Registration#install} runs.
     */
    public static @Nullable Subscriber staged() {
        return INSTALLING.isBound() ? INSTALLING.get() : null;
    }

    /**
     * Associates the listener a native entry dispatches through with what order rules match it by.
     */
    public static void remember(Object listener, Subscriber subscriber) {
        EventRules rules = current;
        if (rules.orderedMods.contains(subscriber.mod)) {
            rules.subscribers.put(listener, subscriber);
        }
    }

    /**
     * Associates wrappers passed to the base list by a custom list with the listener being installed.
     */
    public static void track(IEventListener listener) {
        if (INSTALLING.isBound()) {
            remember(listener, INSTALLING.get());
        }
    }

    /**
     * The rules to consult per post, present only when a rule names a generic type.
     */
    public static @Nullable EventRules variants() {
        return variants;
    }

    /**
     * Whether any generic-type rule targets {@code type} (or any event when {@code type} is null).
     */
    public static boolean hasVariants(@Nullable Class<?> type) {
        EventRules rules = variants;
        return rules != null && (type == null || !rules.dispatchByClass.get(type).variants.isEmpty());
    }

    /**
     * Applies the order of {@code type} to entries sorted by priority. Order rules only move listeners among others of
     * the same priority, and listeners of the same rank keep their place.
     */
    public static void order(@Nullable Class<?> type, List<Entry> sorted) {
        if (type == null || sorted.size() < 2) {
            return;
        }
        Post post = current.dispatchByClass.get(type).base;
        if (!post.order.isEmpty()) {
            sorted.sort(Comparator.comparingInt((Entry entry) -> -entry.priority())
                            .thenComparingInt(entry -> post.rank(entry.rule())));
        }
    }

    /**
     * Whether every post of {@code type} is disabled, before a generic type is known.
     */
    public static boolean disabled(Class<?> type) {
        return current.dispatchByClass.get(type).base.disabled;
    }

    public static void report() {
        EventRules rules = current;
        if (rules.changes.isEmpty() && rules.posts.isEmpty()) {
            return;
        }
        int disabled = 0;
        int priorities = 0;
        for (List<Rule> list : rules.changes.asMap().values()) {
            for (Rule rule : list) {
                if (!rule.matched) {
                    CleanroomLog.strata()
                            .warn("{} {} selector '{}' matched no listener", FILE,
                                    rule.priority == null ? "disable" : "priority", rule.text);
                } else if (rule.priority == null) {
                    disabled++;
                } else {
                    priorities++;
                }
            }
        }
        int events = 0;
        int ordered = 0;
        for (Obj2ObjCursor<EventKey, Post> cursor = rules.posts.cursor(); cursor.hasNext();) {
            cursor.next();
            EventKey key = cursor.key();
            Class<?> type;
            try {
                type = Class.forName(key.event, false, EventRules.class.getClassLoader());
            } catch (ClassNotFoundException | LinkageError e) {
                CleanroomLog.strata().warn("{} event '{}' could not be resolved", FILE, key);
                continue;
            }
            if (!com.cleanroommc.cleanroom.event.Event.class.isAssignableFrom(type)
                    || type.isInterface()
                    || key.generic != null && !IGenericEvent.class.isAssignableFrom(type)) {
                CleanroomLog.strata().warn("{} event '{}' matched no event type", FILE, key);
                continue;
            }
            Post post = cursor.value();
            if (!post.order.isEmpty() && Concurrent.class.isAssignableFrom(type)) {
                CleanroomLog.strata()
                        .warn("{} order for '{}' can't run listeners of one priority in sequence, since they run "
                                        + "at the same time. Give them adjacent priorities instead",
                                FILE, key);
            }
            if (post.disabled) {
                events++;
            }
            for (Rule rule : post.order) {
                if (!rule.matched
                        && rules.subscribers
                                .valueStream()
                                .noneMatch(subscriber -> subscriber.event.isAssignableFrom(type)
                                        && (key.generic == null
                                                || subscriber.generic == null
                                                || key.generic.equals(subscriber.generic))
                                        && rule.selector.test(subscriber))) {
                    CleanroomLog.strata()
                            .warn("{} order selector '{}' matched no listener for {}", FILE, rule.text, key);
                } else {
                    ordered++;
                }
            }
        }
        CleanroomLog.strata()
                .info("{} matched {} listener disables, {} priority overrides, {} order selectors and {} event "
                                + "disables",
                        FILE, disabled, priorities, ordered, events);
    }

    public static String priorityName(byte priority) {
        return PRIORITIES.inverse().getOrDefault(priority, Byte.toString(priority));
    }

    private static EventRules read(byte[] bytes) throws IOException {
        // GameBoot reads this before primers, mappings and mods run
        JsonObject root = SCHEMA.read(JsonDialect.parse(bytes).getAsJsonObject(), FILE);
        Obj2ObjMap<String, List<Rule>> changes = Obj2ObjMap.create();
        Obj2ObjMap<EventKey, Post> posts = Obj2ObjMap.create();
        JsonArray disable = root.has("disable") ? root.get("disable").getAsJsonArray() : new JsonArray();
        for (JsonElement entry : disable) {
            String text = string(entry, "disable");
            if (text.indexOf(':') >= 0) {
                Rule rule = new Rule(text, Selector.read(text, false), null);
                changes.computeIfAbsent(rule.selector.mod, _ -> new ArrayList<>()).add(rule);
            } else {
                posts.computeIfAbsent(EventKey.read(text), key -> new Post(key.generic)).disabled = true;
            }
        }
        JsonObject priorities = root.has("priority") ? root.get("priority").getAsJsonObject() : new JsonObject();
        priorities.entrySet().forEach(entry -> {
            String text = entry.getKey().strip();
            Rule rule = new Rule(text, Selector.read(text, false), priority(entry.getValue(), text));
            changes.computeIfAbsent(rule.selector.mod, _ -> new ArrayList<>()).add(rule);
        });
        JsonObject orders = root.has("order") ? root.get("order").getAsJsonObject() : new JsonObject();
        orders.entrySet().forEach(entry -> {
            EventKey key = EventKey.read(entry.getKey().strip());
            List<Rule> order = new ArrayList<>();
            for (JsonElement value : entry.getValue().getAsJsonArray()) {
                String text = string(value, "order");
                order.add(new Rule(text, Selector.read(text, true), null));
            }
            if (!order.isEmpty()) {
                posts.computeIfAbsent(key, _ -> new Post(key.generic)).order = List.copyOf(order);
            }
        });
        return new EventRules(changes, posts);
    }

    private static byte priority(JsonElement value, String member) {
        if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
            int number = value.getAsInt();
            if (number < Byte.MIN_VALUE || number > Byte.MAX_VALUE || number != value.getAsDouble()) {
                throw new JsonSyntaxException("Expected a priority between -128 and 127 for " + member + ", got "
                                + value);
            }
            return (byte) number;
        }
        String name = string(value, member);
        if (!PRIORITIES.containsKey(name)) {
            throw new JsonSyntaxException("Unknown priority '" + name + "' for " + member);
        }
        return PRIORITIES.get(name);
    }

    /**
     * The priority a rule gives a listener of {@code kind}, or null to keep its own. A priority the listener kind
     * doesn't support is adjusted, with one warning per rule. Monitors keep their priority.
     *
     * @param kind null for a legacy listener
     */
    private static @Nullable Byte priority(Rule rule, Entry.@Nullable Kind kind) {
        byte value = rule.priority;
        Byte out = value;
        String problem = null;
        if (kind == null) {
            byte rounded = ForgeCompiler.priority(ForgeCompiler.bucket(value));
            if (value == Priority.MONITOR) {
                problem = "legacy listeners can't monitor, so they run at LOWEST";
                out = Priority.LOWEST;
            } else if (rounded != value) {
                problem = "legacy listeners run at " + ForgeCompiler.bucket(value);
                out = rounded;
            }
        } else if (kind == Entry.Kind.MONITOR && value != Priority.MONITOR) {
            problem = "monitors stay at MONITOR to see the final veto state";
            out = null;
        } else if (kind == Entry.Kind.VETO && value == Priority.MONITOR) {
            problem = "a listener that vetoes can't monitor, so it runs at LOWEST";
            out = Priority.LOWEST;
        }
        if (problem != null && !rule.warned) {
            rule.warned = true;
            CleanroomLog.strata().warn("{} priority '{}': {}", FILE, rule.text, problem);
        }
        return out;
    }

    private static String string(JsonElement value, String member) {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new JsonSyntaxException("Expected a string in " + member + ", got " + value);
        }
        return value.getAsString().strip();
    }

    /**
     * The array a post of a generic event delivers to, after the rules for its generic type.
     *
     * @param source the lane's compiled array
     * @return null for a disabled post, including if it arrived canceled
     */
    public IEventListener @Nullable [] listeners(Event event, int bus, IEventListener[] source) {
        Dispatch rules = dispatchByClass.get(event.getClass());
        if (rules.variants.isEmpty()) {
            return source;
        }
        Post post = rules.plan(event);
        if (post == rules.base) {
            return source;
        }
        if (post.disabled) {
            return null;
        }
        return post.order.isEmpty() || source.length < 2 ? source : post.ordered(bus, source, subscribers);
    }

    private boolean names(String mod) {
        return changes.containsKey(mod) || orderedMods.contains(mod);
    }

    /**
     * @param kind null for a legacy listener
     */
    private Registration registration(Class<?> event, String target, @Nullable String declared, @Nullable String method,
            @Nullable String name, @Nullable String generic, String mod, Entry.@Nullable Kind kind) {
        List<Rule> changes = this.changes.get(mod);
        boolean ordered = orderedMods.contains(mod);
        Obj2IntMap<String> byEvent = ordinals.get(mod);
        int ordinal = byEvent == null || !byEvent.containsKey(event.getName())
                ? -1
                : byEvent.getAndIncrement(event.getName());
        Subscriber subscriber = new Subscriber(mod, target, declared, method, name, event, generic, ordinal);
        boolean disabled = false;
        Rule priority = null;
        if (changes != null) {
            for (Rule rule : changes) {
                if (rule.selector.test(subscriber)) {
                    rule.matched = true;
                    if (rule.priority == null) {
                        disabled = true;
                    } else {
                        priority = rule;
                    }
                }
            }
        }
        if (disabled && BUILTIN.contains(mod)) {
            CleanroomLog.strata().error("{} disabled {}", FILE, subscriber.selectors().getFirst());
        }
        return new Registration(disabled, priority == null ? null : priority(priority, kind),
                ordered ? subscriber : null);
    }

    /**
     * @param priority   the priority a rule gives the listener, or null to keep its own
     * @param subscriber what order rules match the listener by, present only when a rule orders its mod
     */
    public record Registration(boolean disabled, @Nullable Byte priority, @Nullable Subscriber subscriber) {

        /**
         * The priority to register at, {@code fallback} unless a rule overrides it.
         */
        public byte priority(byte fallback) {
            return priority == null ? fallback : priority;
        }

        public void install(ListenerList list, int bus, EventPriority fallback, IEventListener listener) {
            EventPriority effective = priority == null ? fallback : ForgeCompiler.bucket(priority);
            if (subscriber == null) {
                list.register(bus, effective, listener);
                return;
            }
            remember(listener, subscriber);
            ScopedValue.where(INSTALLING, subscriber).run(() -> list.register(bus, effective, listener));
        }

    }

    /**
     * What selectors match one listener by.
     *
     * @param target   the class that registered the listener
     * @param declared the class declaring the listener method, or null when only a lambda body is known
     * @param method   the listener method, or null when only a lambda body is known
     * @param name     the name the listener was given, or null
     * @param ordinal  the listener's index among its mod's listeners of {@code event}, or -1 when no rule counts them
     */
    public record Subscriber(String mod,
            String target,
            @Nullable String declared,
            @Nullable String method,
            @Nullable String name,
            Class<?> event,
            @Nullable String generic,
            int ordinal) {

        /**
         * The selectors that match this listener, the most specific first.
         */
        public List<String> selectors() {
            var out = new ArrayList<String>(3);
            if (name != null) {
                out.add(mod + ':' + name);
            }
            out.add(method == null
                            ? mod + ':' + target
                            : mod + ':' + (declared == null ? target : declared) + '#' + method);
            if (ordinal >= 0) {
                out.add(mod + ':' + event.getName() + '#' + ordinal);
            }
            return out;
        }

    }

    private record Selector(String mod, @Nullable String owner, @Nullable String method, int ordinal)
            implements Predicate<Subscriber> {

        static Selector read(String text, boolean allowMod) {
            int colon = text.indexOf(':');
            if (colon < 0 && allowMod && !text.isBlank() && text.indexOf('#') < 0) {
                return new Selector(text, null, null, -1);
            }
            if (colon <= 0 || colon == text.length() - 1 || text.indexOf(':', colon + 1) >= 0) {
                throw new JsonSyntaxException("Invalid listener selector '" + text + "'");
            }
            int hash = text.indexOf('#', colon + 1);
            if (hash < 0) {
                return new Selector(text.substring(0, colon), text.substring(colon + 1), null, -1);
            }
            if (hash == colon + 1 || hash == text.length() - 1 || text.indexOf('#', hash + 1) >= 0) {
                throw new JsonSyntaxException("Invalid listener selector '" + text + "'");
            }
            String name = text.substring(hash + 1);
            boolean numbered = Character.isDigit(name.charAt(0));
            return new Selector(text.substring(0, colon), text.substring(colon + 1, hash), numbered ? null : name,
                    numbered ? Integer.parseInt(name) : -1);
        }

        @Override
        public boolean test(Subscriber subscriber) {
            if (!mod.equals(subscriber.mod)) {
                return false;
            }
            if (ordinal >= 0) {
                return ordinal == subscriber.ordinal && owner.equals(subscriber.event.getName());
            }
            if (method == null && owner != null && owner.equals(subscriber.name)) {
                return true;
            }
            return (owner == null || owner.equals(subscriber.target) || owner.equals(subscriber.declared))
                    && (method == null || method.equals(subscriber.method));
        }

    }

    private record EventKey(String event, @Nullable String generic) {

        static EventKey read(String text) {
            int generic = text.indexOf('<');
            if (text.isBlank()
                    || text.indexOf(':') >= 0
                    || text.indexOf('#') >= 0
                    || (generic < 0
                            ? text.indexOf('>') >= 0
                            : generic == 0 || !text.endsWith(">") || generic == text.length() - 2)) {
                throw new JsonSyntaxException("Invalid event selector '" + text + "'");
            }
            return generic < 0
                    ? new EventKey(text, null)
                    : new EventKey(text.substring(0, generic), text.substring(generic + 1, text.length() - 1)
                                    .replace(" ", ""));
        }

        @Override
        public String toString() {
            return generic == null ? event : event + '<' + generic + '>';
        }

    }

    private static final class Rule {

        final String text;
        final Selector selector;
        final @Nullable Byte priority;

        volatile boolean matched;
        volatile boolean warned;

        Rule(String text, Selector selector, @Nullable Byte priority) {
            this.text = text;
            this.selector = selector;
            this.priority = priority;
        }

    }

    private static final class Dispatch {

        final Obj2ObjMap<String, Post> variants = Obj2ObjMap.create();
        final Obj2ObjMap<Type, Post> resolved = Obj2ObjMap.concurrent();

        Post base = DEFAULT;

        Post plan(Event event) {
            if (variants.isEmpty() || !(event instanceof IGenericEvent<?> generic)) {
                return base;
            }
            Type type = generic.getGenericType();
            if (type == null) {
                return base;
            }
            Post post = resolved.get(type);
            return post != null
                    ? post
                    : resolved.computeIfAbsent(type, value -> variants.getOrDefault(value.getTypeName()
                                            .replace(" ", ""),
                                    base));
        }

    }

    private static final class Post {

        private final @Nullable String generic;

        boolean disabled;
        List<Rule> order = List.of();
        private volatile @Nullable Ordered[] cached = new Ordered[0];

        Post(@Nullable String generic) {
            this.generic = generic;
        }

        IEventListener[] ordered(int bus, IEventListener[] source, Obj2ObjMap<Object, Subscriber> subscribers) {
            Ordered[] views = cached;
            Ordered view = bus < views.length ? views[bus] : null;
            return view != null && view.source == source ? view.ordered : rebuild(bus, source, subscribers);
        }

        /**
         * Sorts each priority bucket by rule, keeping the order of listeners with the same rank.
         */
        IEventListener[] arrange(IEventListener[] source, Obj2ObjMap<Object, Subscriber> subscribers) {
            IEventListener[] out = source;
            int[] ranks = new int[source.length];
            int[] offsets = new int[order.size() + 1];
            byte bucket = Priority.NORMAL;
            for (int start = 0; start < source.length;) {
                if (source[start] instanceof EventPriority marker) {
                    bucket = ForgeCompiler.priority(marker);
                    start++;
                    continue;
                }
                // Native listeners carry their own byte, and monitors trail LOWEST without a marker
                byte priority = ForgeCompiler.priority(source[start], bucket);
                Arrays.fill(offsets, 0);
                int end = start;
                int previous = 0;
                boolean changed = false;
                while (end < source.length
                        && !(source[end] instanceof EventPriority)
                        && ForgeCompiler.priority(source[end], bucket) == priority) {
                    int rank = rank(subscribers.get(source[end]));
                    ranks[end++] = rank;
                    offsets[rank]++;
                    changed |= rank < previous;
                    previous = rank;
                }
                if (changed) {
                    if (out == source) {
                        out = source.clone();
                    }
                    int offset = start;
                    for (int i = 0; i < offsets.length; i++) {
                        int count = offsets[i];
                        offsets[i] = offset;
                        offset += count;
                    }
                    for (int i = start; i < end; i++) {
                        out[offsets[ranks[i]]++] = source[i];
                    }
                }
                start = end;
            }
            return out;
        }

        private synchronized IEventListener[] rebuild(int bus, IEventListener[] source,
                Obj2ObjMap<Object, Subscriber> subscribers) {
            Ordered[] views = cached;
            Ordered view = bus < views.length ? views[bus] : null;
            if (view != null && view.source == source) {
                return view.ordered;
            }
            IEventListener[] out = arrange(source, subscribers);
            Ordered[] next = Arrays.copyOf(views, Math.max(bus + 1, views.length));
            next[bus] = new Ordered(source, out);
            cached = next;
            return out;
        }

        private int rank(@Nullable Subscriber subscriber) {
            if (subscriber != null
                    && (generic == null || subscriber.generic == null || generic.equals(subscriber.generic))) {
                for (int i = 0; i < order.size(); i++) {
                    Rule rule = order.get(i);
                    if (rule.selector.test(subscriber)) {
                        rule.matched = true;
                        return i;
                    }
                }
            }
            return order.size();
        }

    }

    private record Ordered(IEventListener[] source, IEventListener[] ordered) { }

}
