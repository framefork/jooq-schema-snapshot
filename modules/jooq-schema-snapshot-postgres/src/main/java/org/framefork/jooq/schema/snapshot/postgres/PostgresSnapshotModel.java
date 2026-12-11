package org.framefork.jooq.schema.snapshot.postgres;

import java.io.Serial;
import java.util.ArrayList;
import java.util.List;
import org.jooq.util.xml.jaxb.Attribute;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jspecify.annotations.Nullable;

/**
 * jOOQ's information_schema model with what it has no place for: the enums, the domains, which attributes of composite types can be null, and the comments
 * of objects whose definition in jOOQ's {@code XMLDatabase} has none. {@link PostgresSnapshotDatabase} reads these.
 */
final class PostgresSnapshotModel extends InformationSchema
{

    @Serial
    private static final long serialVersionUID = 1L;

    private final transient List<EnumType> enumTypes = new ArrayList<>();
    private final transient List<DomainType> domainTypes = new ArrayList<>();
    private final transient List<CompositeType> compositeTypes = new ArrayList<>();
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

    List<Comment> comments()
    {
        return comments;
    }
}
