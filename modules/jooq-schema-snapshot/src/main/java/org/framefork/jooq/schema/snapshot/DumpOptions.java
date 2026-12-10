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
    private final ViewColumnHeader.Mode viewColumnHeader;
    private final Map<String, String> dialectOptions;
    private final List<Pattern> includePatterns;
    private final List<Pattern> excludePatterns;

    /**
     * @param schemas the schemas to dump; empty means {@link SchemaDumper#defaultSchemas}
     * @param includes regular expressions matched against the whole {@code schema.object}; empty means every object of the schemas
     * @param excludes regular expressions matched against the whole {@code schema.object}, applied after the includes, such as {@code app\.flyway_schema_history}
     * @param viewColumnHeader which views get a {@link ViewColumnHeader}
     * @param dialectOptions dialect-specific switches, keyed {@code <dialect>.<name>}; the dumper fails on a key it does not know
     * @throws java.util.regex.PatternSyntaxException when an include or exclude is no valid regular expression
     */
    public DumpOptions(List<String> schemas, List<String> includes, List<String> excludes, ViewColumnHeader.Mode viewColumnHeader, Map<String, String> dialectOptions)
    {
        this.schemas = List.copyOf(schemas);
        this.includes = List.copyOf(includes);
        this.excludes = List.copyOf(excludes);
        this.viewColumnHeader = viewColumnHeader;
        this.dialectOptions = Collections.unmodifiableMap(new LinkedHashMap<>(dialectOptions));
        this.includePatterns = this.includes.stream().map(Pattern::compile).toList();
        this.excludePatterns = this.excludes.stream().map(Pattern::compile).toList();
    }

    /** Every table and view of the connection's default schemas, a header above every view, no dialect options. */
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

    /** Which views get a {@link ViewColumnHeader}. */
    public ViewColumnHeader.Mode viewColumnHeader()
    {
        return viewColumnHeader;
    }

    /** Dialect-specific switches, keyed {@code <dialect>.<name>}. */
    public Map<String, String> dialectOptions()
    {
        return dialectOptions;
    }

    /** Whether the dump takes the object: it matches one of the {@link #includes()}, or there are none, and none of the {@link #excludes()}. */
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
            && viewColumnHeader == that.viewColumnHeader
            && dialectOptions.equals(that.dialectOptions);
    }

    @Override
    public int hashCode()
    {
        return Objects.hash(schemas, includes, excludes, viewColumnHeader, dialectOptions);
    }

    @Override
    public String toString()
    {
        return "DumpOptions[schemas=" + schemas + ", includes=" + includes + ", excludes=" + excludes + ", viewColumnHeader=" + viewColumnHeader
            + ", dialectOptions=" + dialectOptions + "]";
    }

    /** Builds {@link DumpOptions}. */
    public static final class Builder
    {

        private final List<String> schemas = new ArrayList<>();
        private final List<String> includes = new ArrayList<>();
        private final List<String> excludes = new ArrayList<>();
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

        public DumpOptions build()
        {
            return new DumpOptions(schemas, includes, excludes, viewColumnHeader, dialectOptions);
        }

    }

}
