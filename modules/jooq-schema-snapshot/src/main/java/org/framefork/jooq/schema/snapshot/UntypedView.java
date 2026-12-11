package org.framefork.jooq.schema.snapshot;

/**
 * A view whose column types a {@link SnapshotReader} could not tell. jOOQ can generate no class for it.
 *
 * @param location the file and line of the view, such as {@code schema.sql:12}
 * @param reason why the reader cannot tell the types, as a clause that follows a colon
 */
public record UntypedView(String schema, String name, String location, String reason)
{

    /** {@code <schema>.<name>}. */
    public String qualifiedName()
    {
        return schema + "." + name;
    }

}
