package org.framefork.jooq.schema.snapshot;

import org.jspecify.annotations.Nullable;

/**
 * One statement of a snapshot file.
 *
 * @param schema the schema of the object the statement belongs to, or {@code null} for a statement that belongs to no object of a schema: one that selects
 *     the default schema for the statements after it, or one about a schema itself ({@link SnapshotObject.Kind#SCHEMA})
 * @param name the object the statement belongs to, as {@link SnapshotObject#name} names it, so an overloaded routine's name may hold argument types. For a
 *     statement without schema, a name the dialect chooses to identify it; the schema's name for one about a schema itself.
 *     A statement about the schema {@code app} is therefore {@code (null, "app", …)}. With {@code ("app", "app", …)} it would count as an object of
 *     the schema, and the export would accept the dump of a database without any.
 * @param text the statement with the comment lines above it and its terminator
 * @param line the line of the file the statement starts on, its comment lines included
 */
public record SnapshotStatement(@Nullable String schema, String name, String text, int line)
{

    /** {@code <schema>.<name>}, or the bare name for a statement without schema. */
    public String qualifiedName()
    {
        return schema == null ? name : schema + "." + name;
    }

}
