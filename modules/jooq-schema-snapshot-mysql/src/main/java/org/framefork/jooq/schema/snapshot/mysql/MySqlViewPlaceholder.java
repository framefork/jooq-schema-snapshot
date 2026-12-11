package org.framefork.jooq.schema.snapshot.mysql;

import java.util.List;
import java.util.stream.Collectors;
import org.framefork.jooq.schema.snapshot.DumpMode;

/**
 * The select that stands for a view's own in a snapshot with the view mode {@link DumpMode#SIGNATURES}: the view's columns and no rows. MySQL prints no
 * view's select in this form, so {@link MySqlDdlReader} knows a placeholder from a real select.
 */
final class MySqlViewPlaceholder
{

    private MySqlViewPlaceholder()
    {
    }

    /** The placeholder of a view with these columns. */
    static String select(List<String> columns)
    {
        return columns.stream()
            .map(column -> "NULL AS " + MySqlViewColumnHeader.quoteIdentifier(column))
            .collect(Collectors.joining(", ", "select ", " from DUAL where false"));
    }
}
