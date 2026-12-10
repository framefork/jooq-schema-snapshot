package org.framefork.jooq.schema.snapshot;

import org.jspecify.annotations.Nullable;

/**
 * One statement of a snapshot file.
 *
 * @param schema the schema of the object the statement belongs to, or {@code null} for a statement that belongs to no object, such as one that selects
 *     the default schema for the statements after it
 * @param name the object the statement belongs to; for a statement without schema, a name the dialect chooses to identify it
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
