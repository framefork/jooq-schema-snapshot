package org.framefork.jooq.schema.snapshot.postgres;

import java.io.Serial;
import java.util.ArrayList;
import java.util.List;
import org.jooq.meta.InOutDefinition;
import org.jooq.util.xml.jaxb.Attribute;
import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jspecify.annotations.Nullable;

/**
 * jOOQ's information_schema model with what it has no place for: the enums, the domains, which attributes of composite types can be null, the routines, the
 * functions that return rows, and the comments
 * of objects whose definition in jOOQ's {@code XMLDatabase} has none. {@link PostgresSnapshotDatabase} reads these.
 */
final class PostgresSnapshotModel extends InformationSchema
{

    @Serial
    private static final long serialVersionUID = 1L;

    private final transient List<EnumType> enumTypes = new ArrayList<>();
    private final transient List<DomainType> domainTypes = new ArrayList<>();
    private final transient List<CompositeType> compositeTypes = new ArrayList<>();
    private final transient List<Routine> databaseRoutines = new ArrayList<>();
    private final transient List<TableFunction> tableFunctions = new ArrayList<>();
    private final transient List<Comment> comments = new ArrayList<>();

    record EnumType(PostgresName name, @Nullable String comment, List<String> labels)
    {
    }

    /** @param baseType the name of the type at the end of a chain of domains, in {@code pg_type} */
    record DomainType(PostgresName name, String baseType, int length, int precision, int scale, boolean nullable, @Nullable String defaultValue, List<String> checks)
    {
    }

    record CompositeType(PostgresName name, List<CompositeAttribute> attributes)
    {
    }

    record CompositeAttribute(Attribute attribute, boolean nullable)
    {
    }

    /**
     * A function, procedure or aggregate.
     *
     * @param overload jOOQ's number of it when it reads every routine of this name, or null when it is the only one
     * @param trigger whether it is a trigger function, which jOOQ leaves out unless its configuration says otherwise
     * @param returnType what it returns, or null for a routine that jOOQ reads no result of
     */
    record Routine(PostgresName name, @Nullable Integer overload, boolean procedure, boolean aggregate, boolean returnsSet, boolean trigger,
        @Nullable RoutineType returnType, List<Parameter> parameters)
    {
    }

    /** The type of a parameter or a result, as {@code information_schema} reports it. */
    record RoutineType(String dataType, int precision, String schema, String name)
    {
    }

    /** @param overload jOOQ's number for a parameter that shares its name with another one, its position, or null */
    record Parameter(InOutDefinition mode, @Nullable String name, int position, RoutineType type, @Nullable String defaultValue, @Nullable String overload)
    {
    }

    /**
     * A function that returns rows, which jOOQ reads as a table too.
     *
     * @param returnType the type whose rows it returns
     */
    record TableFunction(Routine routine, @Nullable String comment, RoutineType returnType, List<Column> columns)
    {
    }

    /**
     * A comment, by the name of what it is on. jOOQ finds the object by this name, whatever kind of object the comment is on.
     */
    record Comment(String schema, String name, String text)
    {
    }

    /** The enums with at least one label. jOOQ reads no other. */
    List<EnumType> enumTypes()
    {
        return enumTypes;
    }

    List<DomainType> domainTypes()
    {
        return domainTypes;
    }

    List<CompositeType> compositeTypes()
    {
        return compositeTypes;
    }

    List<Routine> databaseRoutines()
    {
        return databaseRoutines;
    }

    /** One of each name, see {@link PostgresLiveDatabase}. */
    List<TableFunction> tableFunctions()
    {
        return tableFunctions;
    }

    List<Comment> comments()
    {
        return comments;
    }
}
