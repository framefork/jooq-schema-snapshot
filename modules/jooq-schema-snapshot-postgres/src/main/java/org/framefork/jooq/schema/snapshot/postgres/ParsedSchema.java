package org.framefork.jooq.schema.snapshot.postgres;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import org.jooq.util.xml.jaxb.ForeignKeyRule;
import org.jspecify.annotations.Nullable;

/** What {@link PostgresDdlReader} found in the files, before {@link PostgresModelBuilder} applies jOOQ's rules to it. */
final class ParsedSchema
{

    /** The schemas' comments by the schemas' names; the empty string for a schema without one. */
    final SortedMap<String, String> schemas = new TreeMap<>();
    final SortedMap<PostgresName, Sequence> sequences = new TreeMap<>();
    final SortedMap<PostgresName, Table> tables = new TreeMap<>();
    /** Where the indexes are defined, by their names. */
    final Map<PostgresName, String> indexLocations = new HashMap<>();

    static final class Sequence
    {
        final String location;
        final String type;
        final BigInteger start;
        final BigInteger increment;
        final BigInteger minimum;
        final BigInteger maximum;
        final boolean cycle;
        @Nullable String comment;

        Sequence(String location, String type, BigInteger start, BigInteger increment, BigInteger minimum, BigInteger maximum, boolean cycle)
        {
            this.location = location;
            this.type = type;
            this.start = start;
            this.increment = increment;
            this.minimum = minimum;
            this.maximum = maximum;
            this.cycle = cycle;
        }
    }

    static final class Table
    {
        final String location;
        final PostgresName name;
        final List<Column> columns = new ArrayList<>();
        final List<Key> keys = new ArrayList<>();
        final List<ForeignKey> foreignKeys = new ArrayList<>();
        final List<Check> checks = new ArrayList<>();
        final List<Index> indexes = new ArrayList<>();
        /** The names of exclusion constraints, the one kind of constraint jOOQ does not read. */
        final List<String> exclusions = new ArrayList<>();
        /** The indexes that foreign keys use, by the foreign key's name, where the reader could not tell. */
        final Map<String, String> referencedIndexes = new HashMap<>();
        final Map<String, String> columnComments = new HashMap<>();
        @Nullable String comment;

        Table(String location, PostgresName name)
        {
            this.location = location;
            this.name = name;
        }

        boolean hasColumn(String column)
        {
            return columns.stream().anyMatch(c -> c.name().equals(column));
        }

        boolean hasConstraint(String constraint)
        {
            return keys.stream().anyMatch(key -> key.name().equals(constraint))
                || hasForeignKey(constraint)
                || checks.stream().anyMatch(check -> check.name().equals(constraint))
                || exclusions.contains(constraint);
        }

        boolean hasForeignKey(String constraint)
        {
            return foreignKeys.stream().anyMatch(foreignKey -> foreignKey.name().equals(constraint));
        }

        boolean hasIdentityColumn()
        {
            return columns.stream().anyMatch(c -> c.identity() != null);
        }
    }

    enum Identity
    {
        ALWAYS, BY_DEFAULT
    }

    /** @param defaultValue the default as PostgreSQL prints it, or null */
    record Column(String name, PostgresType type, boolean notNull, @Nullable Identity identity, @Nullable Generated generated, @Nullable String defaultValue)
    {
    }

    /**
     * How a generated column gets its value.
     *
     * @param option {@code STORED} or {@code VIRTUAL}
     */
    record Generated(String expression, String option)
    {
    }

    /** A primary key or a unique constraint. */
    record Key(String name, boolean primary, List<String> columns)
    {
    }

    /** A foreign key; its columns and the referenced ones pair up by their position. */
    record ForeignKey(String location, String name, List<String> columns, PostgresName referencedTable, List<String> referencedColumns, ForeignKeyRule onDelete, ForeignKeyRule onUpdate)
    {
    }

    /** @param definition the constraint as PostgreSQL prints it, from {@code CHECK} to its end */
    record Check(String name, String definition)
    {
    }

    /** @param included whether the index also holds columns that are no part of its key */
    record Index(String name, boolean unique, List<IndexPart> parts, boolean included)
    {
    }

    /** @param column the column, or null for an expression that jOOQ takes for no column */
    record IndexPart(@Nullable String column, boolean descending)
    {
    }
}
