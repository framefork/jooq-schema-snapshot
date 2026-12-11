package org.framefork.jooq.schema.snapshot.postgres;

import java.util.List;
import java.util.stream.Collectors;
import org.framefork.jooq.schema.snapshot.DumpMode;

/**
 * The select that stands for a view's own in a snapshot with the view mode {@link DumpMode#SIGNATURES}: the view's columns and no rows. PostgreSQL prints
 * no comment in a view's select, so the one here tells {@link PostgresDdlReader} a placeholder from a real select.
 */
final class PostgresViewPlaceholder
{

    private static final String MARKER = "/* body not dumped */";

    private PostgresViewPlaceholder()
    {
    }

    /** A column of a view, both as they are in SQL. */
    record Column(String name, String type)
    {
    }

    /** The placeholder of a view with these columns. */
    static String select(List<Column> columns)
    {
        String list = columns.stream().map(column -> "\n  NULL::" + column.type() + " AS " + column.name()).collect(Collectors.joining(","));
        return MARKER + "\nSELECT" + list + "\nWHERE false";
    }

    static boolean isPlaceholder(String select)
    {
        return select.startsWith(MARKER);
    }
}
