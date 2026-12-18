package org.framefork.jooq.schema.snapshot.postgres;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    final SortedMap<PostgresName, EnumType> enums = new TreeMap<>();
    final SortedMap<PostgresName, CompositeType> composites = new TreeMap<>();
    final SortedMap<PostgresName, Domain> domains = new TreeMap<>();
    final SortedMap<PostgresName, RangeType> ranges = new TreeMap<>();
    /** By their names with the types of their arguments. */
    final SortedMap<PostgresName, Routine> routines = new TreeMap<>();
    /** The types, domains, tables and views that jOOQ generates nothing for. */
    final Set<PostgresName> notGenerated = new HashSet<>();
    /** The names of array types, by the types of their elements, where it is not {@code _<type>}. */
    final Map<PostgresName, String> arrayTypes = new HashMap<>();
    /** Where the types, range types included, domains and tables are defined, which share their names: a table is a type too. */
    final Map<PostgresName, String> typeLocations = new HashMap<>();
    /** Where the indexes are defined, by their names. */
    final Map<PostgresName, String> indexLocations = new HashMap<>();

    /** The domain that a type is, or null. */
    @Nullable Domain domain(PostgresType type)
    {
        return type.isArray() || type.isBuiltIn() ? null : domains.get(new PostgresName(type.schema(), type.name()));
    }

    /** The type with the name jOOQ has for the elements of an array: the name of the array's type without its first character. */
    PostgresType withNameOfArray(PostgresType type)
    {
        String arrayType = type.isArray() && !type.isBuiltIn() ? arrayTypes.get(new PostgresName(type.schema(), type.name())) : null;
        return arrayType == null ? type : type.withName(arrayType.substring(1));
    }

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

    static final class EnumType
    {
        final List<String> labels;
        @Nullable String comment;

        EnumType(List<String> labels)
        {
            this.labels = labels;
        }
    }

    static final class CompositeType
    {
        final List<Attribute> attributes;
        final Map<String, String> attributeComments = new HashMap<>();
        @Nullable String comment;

        CompositeType(List<Attribute> attributes)
        {
            this.attributes = attributes;
        }

        boolean hasAttribute(String attribute)
        {
            return attributes.stream().anyMatch(a -> a.name().equals(attribute));
        }
    }

    /** A range type, of which jOOQ reads only the functions PostgreSQL creates with it. */
    static final class RangeType
    {
        final PostgresType subtype;
        /** The name of the multirange type, or null when jOOQ generates none of its functions. */
        @Nullable final PostgresName multirange;
        @Nullable String comment;

        RangeType(PostgresType subtype, @Nullable PostgresName multirange)
        {
            this.subtype = subtype;
            this.multirange = multirange;
        }
    }

    enum RoutineKind
    {
        FUNCTION, PROCEDURE, AGGREGATE
    }

    /** A function, procedure or aggregate. */
    static final class Routine
    {
        final String location;
        final RoutineKind kind;
        final PostgresName name;
        final List<PostgresParameter> parameters;
        /** The type it returns, or null for a procedure, and for an aggregate until its header line is read. */
        @Nullable PostgresType returnType;
        final boolean returnsSet;
        /** Its number among the routines of its name, or null when it is the only one. */
        @Nullable Integer overload;
        /** Whether a header line says that jOOQ generates this one, of the functions of its name that return rows, as a table. */
        boolean table;
        @Nullable String comment;

        Routine(String location, RoutineKind kind, PostgresName name, List<PostgresParameter> parameters, @Nullable PostgresType returnType, boolean returnsSet)
        {
            this.location = location;
            this.kind = kind;
            this.name = name;
            this.parameters = parameters;
            this.returnType = returnType;
            this.returnsSet = returnsSet;
        }
    }

    record Attribute(String name, PostgresType type)
    {
    }

    static final class Domain
    {
        final String location;
        final PostgresType base;
        final boolean notNull;
        final Set<String> constraints;
        /** The checks as PostgreSQL prints them, without their names. */
        final List<String> checks;
        @Nullable final String defaultValue;
        @Nullable String comment;

        Domain(String location, PostgresType base, boolean notNull, Set<String> constraints, List<String> checks, @Nullable String defaultValue)
        {
            this.location = location;
            this.base = base;
            this.notNull = notNull;
            this.constraints = constraints;
            this.checks = checks;
            this.defaultValue = defaultValue;
        }
    }

    /** The kinds of relation jOOQ reads as tables, with their names in SQL. */
    enum RelationKind
    {
        TABLE("table"), VIEW("view"), MATERIALIZED_VIEW("materialized view");

        final String sqlName;

        RelationKind(String sqlName)
        {
            this.sqlName = sqlName;
        }
    }

    /** A table, view or materialized view. */
    static final class Table
    {
        final RelationKind kind;
        final PostgresName name;
        /** A view's select, or null for a table, and for a view whose select is a {@link org.framefork.schema.dump.format.PostgresViewPlaceholder}. */
        @Nullable String select;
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

        Table(RelationKind kind, PostgresName name)
        {
            this.kind = kind;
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
