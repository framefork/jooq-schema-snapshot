package org.framefork.jooq.schema.snapshot;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * What a {@link SchemaDumper} dumps and how. Built with {@link #builder()}; every field has a default. Immutable, with value semantics.
 *
 * <p>A class and not a record, so the include and exclude patterns are compiled once, when the options are built.
 */
public final class DumpOptions
{

    private final List<String> schemas;
    private final List<String> includes;
    private final List<String> excludes;
    private final DumpMode routines;
    private final DumpMode views;
    private final ViewColumnHeader.Mode viewColumnHeader;
    private final Map<String, String> dialectOptions;
    private final List<Pattern> includePatterns;
    private final List<Pattern> excludePatterns;

    /**
     * Options with the default modes of {@link #routines()} and {@link #views()}; {@link #builder()} sets those too.
     * With {@link ViewColumnHeader.Mode#NEVER}, the view mode is {@link DumpMode#FULL}.
     *
     * @param schemas the schemas to dump; empty means {@link SchemaDumper#defaultSchemas}
     * @param includes regular expressions matched against the whole {@code schema.object}; empty means every object of the schemas
     * @param excludes regular expressions matched against the whole {@code schema.object}, applied after the includes, such as {@code app\.flyway_schema_history}
     * @param viewColumnHeader which views get a {@link ViewColumnHeader}
     * @param dialectOptions dialect-specific switches, keyed {@code <dialect>.<name>}; the dumper fails on a key it does not know
     * @throws java.util.regex.PatternSyntaxException when an include or exclude is no valid regular expression
     */
    public DumpOptions(List<String> schemas, List<String> includes, List<String> excludes, ViewColumnHeader.Mode viewColumnHeader, Map<String, String> dialectOptions)
    {
        this(schemas, includes, excludes, DumpMode.SIGNATURES, defaultViews(viewColumnHeader), viewColumnHeader, dialectOptions);
    }

    private DumpOptions(List<String> schemas, List<String> includes, List<String> excludes, DumpMode routines, DumpMode views, ViewColumnHeader.Mode viewColumnHeader,
        Map<String, String> dialectOptions)
    {
        if (views == DumpMode.SIGNATURES && viewColumnHeader == ViewColumnHeader.Mode.NEVER) {
            throw new IllegalArgumentException("The view mode signatures needs the view column headers that the header mode never leaves out."
                + " Use another header mode, or the view mode full or none");
        }
        this.schemas = List.copyOf(schemas);
        this.includes = List.copyOf(includes);
        this.excludes = List.copyOf(excludes);
        this.routines = routines;
        this.views = views;
        this.viewColumnHeader = viewColumnHeader;
        this.dialectOptions = Collections.unmodifiableMap(new LinkedHashMap<>(dialectOptions));
        this.includePatterns = this.includes.stream().map(Pattern::compile).toList();
        this.excludePatterns = this.excludes.stream().map(Pattern::compile).toList();
    }

    /** Signatures, unless the header mode keeps their column types out of the dump. */
    private static DumpMode defaultViews(ViewColumnHeader.Mode viewColumnHeader)
    {
        return viewColumnHeader == ViewColumnHeader.Mode.NEVER ? DumpMode.FULL : DumpMode.SIGNATURES;
    }

    /** Every object of the connection's default schemas, routines and views as signatures, a header above every view, no dialect options. */
    public static DumpOptions defaults()
    {
        return builder().build();
    }

    public static Builder builder()
    {
        return new Builder();
    }

    /** The schemas to dump; empty means {@link SchemaDumper#defaultSchemas}. */
    public List<String> schemas()
    {
        return schemas;
    }

    /** Regular expressions matched against the whole {@code schema.object}; empty means every object of the schemas. */
    public List<String> includes()
    {
        return includes;
    }

    /** Regular expressions matched against the whole {@code schema.object}, applied after the includes. */
    public List<String> excludes()
    {
        return excludes;
    }

    /** How much of the functions and procedures the dump holds. {@link DumpMode#SIGNATURES} by default. */
    public DumpMode routines()
    {
        return routines;
    }

    /**
     * How much of the views and materialized views the dump holds. {@link DumpMode#SIGNATURES} by default, or {@link DumpMode#FULL} with
     * {@link ViewColumnHeader.Mode#NEVER}.
     */
    public DumpMode views()
    {
        return views;
    }

    /** Which views get a {@link ViewColumnHeader}. With the view mode {@link DumpMode#SIGNATURES}, all of them do. */
    public ViewColumnHeader.Mode viewColumnHeader()
    {
        return viewColumnHeader;
    }

    /** Dialect-specific switches, keyed {@code <dialect>.<name>}. */
    public Map<String, String> dialectOptions()
    {
        return dialectOptions;
    }

    /**
     * Whether the dump takes the object: it matches one of the {@link #includes()}, or there are none, and none of the {@link #excludes()}. The modes
     * of {@link #routines()} and {@link #views()} apply on top of this. Schemas ({@link org.framefork.schema.dump.ObjectKind#SCHEMA}) are not subject to the patterns:
     * the dump holds the ones {@link #schemas()} names.
     *
     * @param object the object's bare name. A routine's name comes without argument types, so a pattern selects every overload of it or none.
     */
    public boolean selects(String schema, String object)
    {
        String qualifiedName = schema + "." + object;
        boolean included = includePatterns.isEmpty() || includePatterns.stream().anyMatch(pattern -> pattern.matcher(qualifiedName).matches());
        return included && excludePatterns.stream().noneMatch(pattern -> pattern.matcher(qualifiedName).matches());
    }

    /** The value of a dialect option, or {@code null} when it is not set. */
    public @Nullable String dialectOption(String key)
    {
        return dialectOptions.get(key);
    }

    /**
     * Fails on a dialect option the dumper does not know, naming the ones it does.
     *
     * @param dialectId the dumper's dialect, for the message
     * @param knownKeys the full keys the dumper reads, such as {@code mysql.stripTableOptions}
     * @throws IllegalArgumentException on an unknown key
     */
    public void requireKnownDialectOptions(String dialectId, Set<String> knownKeys)
    {
        Set<String> unknown = new TreeSet<>(dialectOptions.keySet());
        unknown.removeAll(knownKeys);
        if (!unknown.isEmpty()) {
            throw new IllegalArgumentException("Unknown dump options for the " + dialectId + " dialect: " + String.join(", ", unknown)
                + "; it knows " + (knownKeys.isEmpty() ? "none" : String.join(", ", new TreeSet<>(knownKeys))));
        }
    }

    @Override
    public boolean equals(@Nullable Object other)
    {
        return other instanceof DumpOptions that
            && schemas.equals(that.schemas)
            && includes.equals(that.includes)
            && excludes.equals(that.excludes)
            && routines == that.routines
            && views == that.views
            && viewColumnHeader == that.viewColumnHeader
            && dialectOptions.equals(that.dialectOptions);
    }

    @Override
    public int hashCode()
    {
        return Objects.hash(schemas, includes, excludes, routines, views, viewColumnHeader, dialectOptions);
    }

    @Override
    public String toString()
    {
        return "DumpOptions[schemas=" + schemas + ", includes=" + includes + ", excludes=" + excludes + ", routines=" + routines + ", views=" + views + ", viewColumnHeader=" + viewColumnHeader
            + ", dialectOptions=" + dialectOptions + "]";
    }

    /** Builds {@link DumpOptions}. */
    public static final class Builder
    {

        private final List<String> schemas = new ArrayList<>();
        private final List<String> includes = new ArrayList<>();
        private final List<String> excludes = new ArrayList<>();
        private DumpMode routines = DumpMode.SIGNATURES;
        private @Nullable DumpMode views;
        private ViewColumnHeader.Mode viewColumnHeader = ViewColumnHeader.Mode.ALWAYS;
        private final Map<String, String> dialectOptions = new LinkedHashMap<>();

        private Builder()
        {
        }

        public Builder schemas(String... schemas)
        {
            return schemas(List.of(schemas));
        }

        public Builder schemas(Collection<String> schemas)
        {
            this.schemas.addAll(schemas);
            return this;
        }

        public Builder includes(String... patterns)
        {
            return includes(List.of(patterns));
        }

        public Builder includes(Collection<String> patterns)
        {
            this.includes.addAll(patterns);
            return this;
        }

        public Builder excludes(String... patterns)
        {
            return excludes(List.of(patterns));
        }

        public Builder excludes(Collection<String> patterns)
        {
            this.excludes.addAll(patterns);
            return this;
        }

        public Builder routines(DumpMode mode)
        {
            this.routines = mode;
            return this;
        }

        public Builder views(DumpMode mode)
        {
            this.views = mode;
            return this;
        }

        public Builder viewColumnHeader(ViewColumnHeader.Mode mode)
        {
            this.viewColumnHeader = mode;
            return this;
        }

        public Builder dialectOption(String key, String value)
        {
            this.dialectOptions.put(key, value);
            return this;
        }

        public Builder dialectOptions(Map<String, String> options)
        {
            this.dialectOptions.putAll(options);
            return this;
        }

        /** @throws IllegalArgumentException when the view mode {@link DumpMode#SIGNATURES} was set together with {@link ViewColumnHeader.Mode#NEVER} */
        public DumpOptions build()
        {
            return new DumpOptions(schemas, includes, excludes, routines, views != null ? views : defaultViews(viewColumnHeader), viewColumnHeader, dialectOptions);
        }

    }

}
