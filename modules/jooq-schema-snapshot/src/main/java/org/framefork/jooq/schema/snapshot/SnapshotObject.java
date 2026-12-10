package org.framefork.jooq.schema.snapshot;

import java.util.List;

/**
 * One object of a snapshot file, as a dumper hands it to {@link SnapshotFile#join}.
 *
 * @param schema the object's schema
 * @param name the object's name
 * @param kind what the object is, which decides its place in the file
 * @param headerLines the comment lines above the statement, such as a {@link ViewColumnHeader}, each without a line break
 * @param statement the statement, schema-qualified, without its terminating {@code ;}; a dialect that needs several statements for one object,
 *     such as a table and its indexes, joins them here with their terminators and leaves out only the last one
 */
public record SnapshotObject(String schema, String name, Kind kind, List<String> headerLines, String statement)
{

    public SnapshotObject
    {
        headerLines = List.copyOf(headerLines);
        for (String line : headerLines) {
            if (line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0) {
                throw new IllegalArgumentException("A header line of " + schema + "." + name + " spans more than one line: " + line);
            }
        }
        if (statement.stripTrailing().endsWith(";")) {
            throw new IllegalArgumentException("The statement of " + schema + "." + name + " must not end with ';', SnapshotFile adds it");
        }
    }

    public static SnapshotObject of(Kind kind, String schema, String name, String statement)
    {
        return new SnapshotObject(schema, name, kind, List.of(), statement);
    }

    public static SnapshotObject table(String schema, String name, String statement)
    {
        return new SnapshotObject(schema, name, Kind.TABLE, List.of(), statement);
    }

    public static SnapshotObject view(String schema, String name, List<String> headerLines, String statement)
    {
        return new SnapshotObject(schema, name, Kind.VIEW, headerLines, statement);
    }

    /**
     * The kinds of object a snapshot holds, in the order they appear in the file: the order the file loads into an empty server, each kind after
     * the kinds it can depend on. A dialect uses the kinds its database has; MySQL has tables and views only.
     */
    public enum Kind
    {
        /** A user-defined type, such as an enum or a composite type. */
        TYPE,
        /** A domain: a data type with constraints, which may use a type. */
        DOMAIN,
        /** A sequence, which a table's default may use. */
        SEQUENCE,
        /** A table, with its constraints and indexes. */
        TABLE,
        /** A view. A view over another view is ordered by name only. */
        VIEW,
        /** A materialized view, which may select from views. */
        MATERIALIZED_VIEW,
    }

}
