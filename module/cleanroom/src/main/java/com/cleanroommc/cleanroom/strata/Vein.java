/*
 * Copyright (c) 2026 CleanroomMC contributors
 *
 * This file is licensed under the CleanroomMC License Version 1.0.
 * See the applicable LICENSE file in this directory or a parent directory
 * for the full licence terms.
 *
 * This is visible-source software and is not open-source software.
 */

package com.cleanroommc.cleanroom.strata;

import com.cleanroommc.cleanroom.strata.event.VeinChangedEvent;
import com.cleanroommc.cleanroom.strata.merge.Accumulated;
import com.cleanroommc.cleanroom.strata.merge.Deposit;
import com.cleanroommc.cleanroom.strata.merge.Overrides;
import com.cleanroommc.cleanroom.strata.merge.StrataMerge;
import com.cleanroommc.cleanroom.strata.source.Stratum;
import com.cleanroommc.cleanroom.strata.sync.SyncSchema;
import com.cleanroommc.cleanroom.util.Identifier;
import com.cleanroommc.cleanroom.util.Namespaced;

import org.jspecify.annotations.Nullable;

import net.minecraftforge.fml.common.FMLCommonHandler;
import net.minecraftforge.fml.relauncher.Side;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * A layered category owned by Strata, and its live result on each side.
 * <p>
 * Start with {@link #server} or {@link #client} and a {@link Decoder}, then combine the layers, bake the result and
 * {@link Builder#build}. {@link Builder#sync} sends a server category's result to clients.
 *
 * @param <E> the entry type decoded from files and contributed in code
 * @param <R> the published result type
 */
public final class Vein<E, R> {

    final Builder<E, Object, R> spec;
    private final String key;

    private volatile @Nullable R server;
    private volatile @Nullable R client;
    private volatile R startup;

    @SuppressWarnings("unchecked")
    private Vein(Builder<E, ?, R> spec, R empty) {
        this.spec = (Builder<E, Object, R>) spec;
        this.key = spec.basin.id() + '/' + spec.category;
        this.startup = empty;
    }

    /**
     * Starts a category of {@link Basin#DATA}, or of another server basin set with {@link Builder#basin}. The result is
     * every file and contribution, lowest layer first, until the builder says otherwise.
     */
    public static <E> Builder<E, List<Deposit<E>>, List<Deposit<E>>> server(String category, Decoder<E> decoder) {
        return new Builder<>(category, decoder, Basin.DATA);
    }

    /**
     * Starts a category of {@link Basin#ASSETS}, or of another client basin set with {@link Builder#basin}.
     */
    public static <E> Builder<E, List<Deposit<E>>, List<Deposit<E>>> client(String category, Decoder<E> decoder) {
        return new Builder<>(category, decoder, Basin.ASSETS);
    }

    /**
     * @return {@code <basin>/<category>}
     */
    public String key() {
        return key;
    }

    public String category() {
        return spec.category;
    }

    public Basin basin() {
        return spec.basin;
    }

    public R empty() {
        return Objects.requireNonNull(spec.empty);
    }

    /**
     * @return what the server sends to clients, or null when it sends nothing
     */
    public @Nullable SyncSchema<R> schema() {
        return spec.schema;
    }

    /**
     * @return whether a client without this synced category can't join
     */
    public boolean required() {
        return spec.required;
    }

    /**
     * @return the result on the side that calls
     */
    public R live() {
        return live(FMLCommonHandler.instance().getEffectiveSide());
    }

    /**
     * @return the side's last result, else the one of {@link #prepareNow}, else {@link #empty}
     */
    public R live(Side side) {
        return Objects.requireNonNullElse(side.isServer() ? server : client, startup);
    }

    /**
     * Bakes this category and its dependencies before any side loads, and keeps the result for both.
     */
    public R prepareNow() {
        return StrataSystem.pipeline().prepareNow(this);
    }

    /**
     * Reads a dependency from inside a decoder, merge or bake.
     */
    public R prepared() {
        if (finishes()) {
            throw new IllegalStateException("Strata category '" + key
                            + "' finishes on the game thread, so prepared() can't read it");
        }
        return Preparation.prepared(this);
    }

    /**
     * Reads a dependency from inside a check.
     *
     * @return null when the dependency has no valid result
     */
    public @Nullable R checked() {
        return StrataPipeline.checked(this);
    }

    @Override
    public String toString() {
        return key;
    }

    /**
     * @return the result of its own side's last reload, or null before the first
     */
    public @Nullable R applied() {
        return basin().side().isServer() ? server : client;
    }

    /**
     * Installs a result. When the category's hook throws, the previous result is installed again.
     */
    public void apply(Side side, R result) {
        Consumer<? super R> hook = side.isServer() ? spec.serverApply : spec.clientApply;
        R previous = side.isServer() ? server : client;
        try {
            hook.accept(result);
        } catch (Throwable t) {
            if (previous != null) {
                try {
                    hook.accept(previous);
                } catch (Throwable again) {
                    t.addSuppressed(again);
                }
            }
            throw t;
        }
        R stale = live(side);
        if (side.isServer()) {
            server = result;
        } else {
            client = result;
        }
        changed(side, stale, result);
    }

    /**
     * Forgets the side's result.
     */
    public void reset(Side side) {
        R stale = live(side);
        if (side.isServer()) {
            server = null;
        } else {
            client = null;
        }
        changed(side, stale, live(side));
    }

    public List<Decoder<E>> decoders() {
        return spec.decoders;
    }

    /**
     * @return the decoder whose suffix {@code file} has, else the first
     */
    public Decoder<E> decoder(String file) {
        for (Decoder<E> decoder : spec.decoders) {
            if (file.endsWith(decoder.suffix())) {
                return decoder;
            }
        }
        return spec.decoders.getFirst();
    }

    /**
     * @return the root its files are read under
     */
    public String directory() {
        return spec.directory == null ? spec.basin.directory() : spec.directory;
    }

    public boolean namespaceFile() {
        return spec.namespaceFile;
    }

    public boolean reads(Namespaced id) {
        return spec.reads.test(id);
    }

    /**
     * Whether the game jar, Forge mods and old resource packs keep it at {@code assets/<ns>/<category>/}.
     */
    public boolean legacyAssets() {
        return spec.legacyAssets;
    }

    /**
     * Whether worlds from before Strata kept it at {@code <world>/data/<category>/<ns>/}, which moves to
     * {@code <world>/strata/legacy/data/<ns>/<category>/} when the world starts.
     */
    public boolean legacyWorld() {
        return spec.legacyWorld;
    }

    boolean finishes() {
        return spec.finish != null;
    }

    boolean checksFinish() {
        return spec.finish == null || spec.check != null;
    }

    @Nullable
    Object prepare(List<Deposit<E>> entries) {
        return spec.prepare.apply(entries);
    }

    @SuppressWarnings("unchecked")
    @Nullable
    R finish(Object prepared) {
        return spec.finish == null ? (R) prepared : spec.finish.apply(prepared);
    }

    @SuppressWarnings("unchecked")
    @Nullable
    R check(Object prepared, List<String> problems) {
        R checked = spec.check == null ? null : spec.check.apply(prepared, problems);
        return checked == null && spec.finish == null ? (R) prepared : checked;
    }

    @SuppressWarnings("unchecked")
    void startup(Object result) {
        Side side = FMLCommonHandler.instance().getEffectiveSide();
        R stale = live(side);
        startup = (R) result;
        changed(side, stale, live(side));
    }

    private void changed(Side side, R stale, R live) {
        if (live == stale) {
            return;
        }
        StrataPipeline.guarded("A VeinChangedEvent listener threw for category '" + key + "'",
                () -> VeinChangedEvent.post(side, this, stale, live));
    }

    /**
     * Takes the entries of one contribution or edit while its callback runs.
     */
    public static final class Entries<E> {

        private final List<Deposit<E>> out;
        private final Stratum stratum;
        private final Vein<E, ?> vein;
        private final Thread owner = Thread.currentThread();

        private boolean open = true;

        Entries(List<Deposit<E>> out, Stratum stratum, Vein<E, ?> vein) {
            this.out = out;
            this.stratum = stratum;
            this.vein = vein;
        }

        public Entries<E> add(Namespaced id, E value) {
            return append(new Deposit<>(id, stratum, Objects.requireNonNull(value)));
        }

        public Entries<E> add(String id, E value) {
            return add(Identifier.parse(id), value);
        }

        public Entries<E> remove(Namespaced id) {
            return append(Deposit.removal(id, stratum));
        }

        public Entries<E> remove(String id) {
            return remove(Identifier.parse(id));
        }

        void close() {
            open = false;
        }

        private Entries<E> append(Deposit<E> entry) {
            if (!open || Thread.currentThread() != owner) {
                throw new IllegalStateException("Strata category '" + vein + "' takes entries from '" + stratum.name()
                                + "' only while its callback runs, on the callback's thread");
            }
            out.add(entry);
            return this;
        }

    }

    /**
     * Describes a category. Steps that change the result's type return a new builder and come before every callback
     * that takes the result.
     *
     * @param <E> the entry type
     * @param <P> what the workers prepare
     * @param <R> the published result type
     */
    public static final class Builder<E, P, R> {

        final String category;

        List<Decoder<E>> decoders;
        Basin basin;
        @Nullable String directory;
        boolean legacyAssets;
        boolean legacyWorld;
        boolean namespaceFile;
        Predicate<Namespaced> reads = _ -> true;

        Function<List<Deposit<E>>, ? extends P> prepare;
        @Nullable Function<? super P, ? extends R> finish;
        @Nullable R empty;
        @Nullable BiFunction<? super P, List<String>, ? extends @Nullable R> check;
        @Nullable SyncSchema<R> schema;
        boolean required = true;
        Consumer<? super R> serverApply = _ -> { };
        Consumer<? super R> clientApply = _ -> { };

        List<Vein<?, ?>> after = List.of();
        List<Vein<?, ?>> before = List.of();
        List<String> afterKeys = List.of();
        List<String> beforeKeys = List.of();
        List<Consumer<Entries<E>>> entries = List.of();
        List<Consumer<Entries<E>>> edits = List.of();

        private boolean merged;
        private boolean typed;

        @SuppressWarnings("unchecked")
        private Builder(String category, Decoder<E> decoder, Basin basin) {
            StrataRegistry.validateCategory(category);
            this.category = category;
            this.decoders = List.of(decoder);
            this.basin = basin;
            this.prepare = entries -> (P) List.copyOf(entries);
            this.empty = (R) List.of();
        }

        @SuppressWarnings("unchecked")
        private Builder(Builder<E, ?, ?> from, boolean keepResult) {
            this.category = from.category;
            this.decoders = from.decoders;
            this.basin = from.basin;
            this.directory = from.directory;
            this.legacyAssets = from.legacyAssets;
            this.legacyWorld = from.legacyWorld;
            this.namespaceFile = from.namespaceFile;
            this.reads = from.reads;
            this.prepare = (Function<List<Deposit<E>>, ? extends P>) from.prepare;
            this.finish = (Function<? super P, ? extends R>) from.finish;
            this.empty = keepResult ? (R) from.empty : null;
            this.check = keepResult ? (BiFunction<? super P, List<String>, ? extends @Nullable R>) from.check : null;
            this.schema = keepResult ? (SyncSchema<R>) from.schema : null;
            this.required = from.required;
            this.serverApply = keepResult ? (Consumer<? super R>) from.serverApply : _ -> { };
            this.clientApply = keepResult ? (Consumer<? super R>) from.clientApply : _ -> { };
            this.after = from.after;
            this.before = from.before;
            this.afterKeys = from.afterKeys;
            this.beforeKeys = from.beforeKeys;
            this.entries = from.entries;
            this.edits = from.edits;
            this.merged = from.merged;
            this.typed = keepResult && from.typed;
        }

        private static <T> List<T> append(List<T> list, List<? extends T> more) {
            return Stream.<T>concat(list.stream(), more.stream()).toList();
        }

        /**
         * Keeps each id's highest entry.
         */
        public Builder<E, Overrides<E>, Overrides<E>> overriding() {
            return merge(entries -> StrataMerge.overriding(category, entries), Overrides.empty());
        }

        /**
         * Keeps every entry of an id, lowest layer first, for a category that picks one later.
         */
        public Builder<E, Map<Namespaced, List<Deposit<E>>>, Map<Namespaced, List<Deposit<E>>>> candidates() {
            return merge(entries -> StrataMerge.candidates(category, entries), Map.of());
        }

        /**
         * Joins the values of an id's entries.
         */
        public <V> Builder<E, Overrides<Accumulated<V>>, Overrides<Accumulated<V>>> accumulating(Function<E, List<V>> values) {
            return merge(entries -> StrataMerge.accumulating(category, entries, values), Overrides.empty());
        }

        /**
         * Joins the values of an id's entries, and takes out what a higher entry excludes.
         */
        public <V> Builder<E, Overrides<Accumulated<V>>, Overrides<Accumulated<V>>> accumulating(
                Function<E, List<V>> values, Function<E, List<V>> exclude) {
            return merge(entries -> StrataMerge.accumulating(category, entries, values, exclude), Overrides.empty());
        }

        /**
         * Combines the entries of every layer, lowest first.
         */
        public <Q> Builder<E, Q, Q> merge(Function<List<Deposit<E>>, Q> merge) {
            return merge(merge, null);
        }

        private <Q> Builder<E, Q, Q> merge(Function<List<Deposit<E>>, Q> merge, @Nullable Q empty) {
            if (merged || finish != null) {
                throw new IllegalStateException("Strata category '" + category + "' merges its layers twice");
            }
            Builder<E, Q, Q> next = retyped("its merge");
            next.prepare = merge;
            next.empty = empty;
            return next;
        }

        /**
         * Turns the prepared value into another on a worker.
         */
        public <Q> Builder<E, Q, Q> bake(Function<? super P, ? extends Q> bake) {
            if (finish != null) {
                throw new IllegalStateException("Strata category '" + category + "' bakes after it finishes");
            }
            Function<List<Deposit<E>>, ? extends P> prepare = this.prepare;
            Builder<E, Q, Q> next = retyped("bake()");
            next.prepare = entries -> bake.apply(prepare.apply(entries));
            return next;
        }

        /**
         * Turns the prepared value into the result on the game thread.
         */
        public <Q> Builder<E, P, Q> finish(Function<? super P, ? extends Q> finish) {
            if (this.finish != null) {
                throw new IllegalStateException("Strata category '" + category + "' finishes twice");
            }
            Builder<E, P, Q> next = retyped("finish()");
            next.finish = finish;
            return next;
        }

        /**
         * What the category holds before it loads. Every merge but the built-in ones needs it.
         */
        public Builder<E, P, R> empty(R empty) {
            this.empty = empty;
            typed = true;
            return this;
        }

        /**
         * Looks for problems without applying anything, for {@code /strata check}.
         */
        public Builder<E, P, R> check(BiFunction<? super P, List<String>, ? extends @Nullable R> check) {
            this.check = check;
            typed = true;
            return this;
        }

        /**
         * Sends the server's result to clients.
         */
        public Builder<E, P, R> sync(SyncSchema<R> schema) {
            this.schema = schema;
            typed = true;
            return this;
        }

        /**
         * Lets clients without this synced category join, and skips it for them.
         */
        public Builder<E, P, R> optional() {
            required = false;
            return this;
        }

        /**
         * Installs each new result on {@code side}'s game thread. When it throws, the category keeps its previous one.
         */
        public Builder<E, P, R> onApply(Side side, Consumer<? super R> hook) {
            if (side.isServer()) {
                serverApply = hook;
            } else {
                clientApply = hook;
            }
            typed = true;
            return this;
        }

        public Builder<E, P, R> basin(Basin basin) {
            if (basin.side() != this.basin.side()) {
                throw new IllegalArgumentException("Strata category '" + category + "' lives on the "
                                + this.basin.side() + " side, and basin '" + basin + "' doesn't");
            }
            this.basin = basin;
            return this;
        }

        public Builder<E, P, R> after(Vein<?, ?>... dependencies) {
            after = append(after, List.of(dependencies));
            return this;
        }

        public Builder<E, P, R> before(Vein<?, ?>... dependents) {
            before = append(before, List.of(dependents));
            return this;
        }

        public Builder<E, P, R> afterIfPresent(String... dependencies) {
            afterKeys = append(afterKeys, List.of(dependencies));
            return this;
        }

        public Builder<E, P, R> beforeIfPresent(String... dependents) {
            beforeKeys = append(beforeKeys, List.of(dependents));
            return this;
        }

        /**
         * Reads one file per namespace, named after the category.
         */
        public Builder<E, P, R> namespaceFile() {
            namespaceFile = true;
            return this;
        }

        /**
         * Skips the files whose id fails {@code reads}.
         */
        public Builder<E, P, R> reads(Predicate<Namespaced> reads) {
            this.reads = reads;
            return this;
        }

        /**
         * Adds entries from code below every file.
         */
        public Builder<E, P, R> entries(Consumer<Entries<E>> entries) {
            this.entries = append(this.entries, List.of(entries));
            return this;
        }

        /**
         * Adds entries from code above every mod's files and below every pack's.
         */
        public Builder<E, P, R> edits(Consumer<Entries<E>> edits) {
            this.edits = append(this.edits, List.of(edits));
            return this;
        }

        public Vein<E, R> build() {
            if (empty == null) {
                throw new IllegalStateException("Strata category '" + category + "' declares no empty value");
            }
            if (schema != null && !basin.side().isServer()) {
                throw new IllegalStateException("Strata category '" + category
                                + "' lives on the client, so it has nothing to sync");
            }
            return new Vein<>(new Builder<>(this, true), empty);
        }

        /**
         * Reads the files under another root than the basin's.
         */
        Builder<E, P, R> directory(String directory) {
            this.directory = directory;
            return this;
        }

        Builder<E, P, R> legacyAssets() {
            legacyAssets = true;
            return this;
        }

        Builder<E, P, R> legacyWorld() {
            legacyWorld = true;
            return this;
        }

        /**
         * Reads a second file format, told apart by its suffix.
         */
        Builder<E, P, R> also(Decoder<E> decoder) {
            decoders = append(decoders, List.of(decoder));
            return this;
        }

        /**
         * No field that takes the old type survives this, since {@code typed} rejects them.
         */
        private <Q, S> Builder<E, Q, S> retyped(String step) {
            if (typed) {
                throw new IllegalStateException("Strata category '" + category
                                + "' sets a callback that takes the result before " + step
                                + ", which changes its type");
            }
            Builder<E, Q, S> next = new Builder<>(this, false);
            next.merged = true;
            return next;
        }

    }

}
