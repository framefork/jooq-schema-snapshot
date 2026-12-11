package org.framefork.jooq.schema.snapshot.mysql;

import org.framefork.jooq.schema.snapshot.ViewColumnHeader;
import org.jspecify.annotations.Nullable;

/**
 * The MySQL payload of a {@link ViewColumnHeader} line: MySQL's own column definition as {@code SHOW CREATE TABLE} prints it, built from a row of
 * {@code information_schema.COLUMNS}, so {@link MySqlDdlReader} reads it with the same column parser as a table's columns:
 *
 * <pre>
 * -- @column `id` bigint unsigned NOT NULL DEFAULT '0'
 * -- @column `date` datetime DEFAULT NULL
 * CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `app`.`v` AS select …
 * </pre>
 */
public final class MySqlViewColumnHeader
{

    private MySqlViewColumnHeader()
    {
    }

    /**
     * One header line from a row of {@code information_schema.COLUMNS}.
     *
     * @param columnName {@code COLUMN_NAME}
     * @param columnType {@code COLUMN_TYPE}, such as {@code bigint unsigned} or {@code enum('A','B')}
     *     with {@code CHARACTER SET} and the character set behind it where that decides the length of a text type, as {@code utf16} does
     * @param nullable {@code IS_NULLABLE = 'YES'}
     * @param columnDefault {@code COLUMN_DEFAULT}, the raw stored value, or {@code null}
     */
    public static String line(String columnName, String columnType, boolean nullable, @Nullable String columnDefault)
    {
        return line(columnName, columnType, nullable, columnDefault, "");
    }

    /**
     * One header line from a row of {@code information_schema.COLUMNS}, with the column's comment, which a view column takes from the table column it
     * selects.
     *
     * @param columnComment {@code COLUMN_COMMENT}; the empty string writes none
     */
    public static String line(String columnName, String columnType, boolean nullable, @Nullable String columnDefault, String columnComment)
    {
        StringBuilder payload = new StringBuilder(quoteIdentifier(columnName)).append(' ').append(columnType);
        if (!nullable) {
            payload.append(" NOT NULL");
        }
        if (columnDefault != null) {
            payload.append(" DEFAULT ").append(quoteString(columnDefault));
        } else if (nullable) {
            payload.append(" DEFAULT NULL");
        }
        if (!columnComment.isEmpty()) {
            payload.append(" COMMENT ").append(quoteString(columnComment));
        }
        return ViewColumnHeader.line(payload.toString());
    }

    static String quoteIdentifier(String identifier)
    {
        return "`" + identifier.replace("`", "``") + "`";
    }

    /** A MySQL string literal that {@link MySqlDdlReader} reads back to {@code value}, on one line. */
    static String quoteString(String value)
    {
        StringBuilder quoted = new StringBuilder("'");
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '\\' -> quoted.append("\\\\");
                case '\'' -> quoted.append("''");
                case '\n' -> quoted.append("\\n");
                case '\r' -> quoted.append("\\r");
                default -> quoted.append(ch);
            }
        }
        return quoted.append('\'').toString();
    }
}
