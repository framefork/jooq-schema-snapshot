package org.framefork.jooq.schema.snapshot.mysql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jooq.util.xml.jaxb.Routine;
import org.jooq.util.xml.jaxb.Table;
import org.jspecify.annotations.Nullable;

/**
 * Puts back the whitespace of table, column and routine comments in an information_schema model that jOOQ's XMLGenerator exported from a live MySQL.
 * MySQLDatabase reads the comments verbatim, but the export changes them: XMLGenerator's writer turns tabs into spaces, an XML parser turns CRLF into
 * LF, and jOOQ's {@code MiniJAXB.unmarshal} trims every comment. The generated Java comes from the verbatim comments, and {@link MySqlDdlReader} keeps
 * them verbatim too; this makes the live model hold them as well.
 *
 * <p>A comment is only replaced when the live model holds the {@code information_schema} value with other whitespace, so anything else jOOQ does to a
 * comment still shows in the drift check.
 */
public final class MySqlLiveComments
{

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private MySqlLiveComments()
    {
    }

    /** Reads the table, column and routine comments of the model's schemas from {@code connection} and restores their whitespace in place. */
    public static void restoreWhitespace(InformationSchema info, Connection connection) throws SQLException
    {
        Map<List<String>, String> tableComments = new HashMap<>();
        Map<List<String>, String> columnComments = new HashMap<>();
        Map<List<String>, String> routineComments = new HashMap<>();
        for (var schema : info.getSchemata()) {
            String name = schema.getSchemaName();
            // MySQLDatabase reads no comment of a view; information_schema reports the word VIEW for it.
            try (PreparedStatement statement = connection.prepareStatement(
                "SELECT TABLE_NAME, TABLE_COMMENT FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? AND TABLE_TYPE <> 'VIEW'")) {
                statement.setString(1, name);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        tableComments.put(List.of(name, rs.getString(1)), Objects.requireNonNullElse(rs.getString(2), ""));
                    }
                }
            }
            try (PreparedStatement statement = connection.prepareStatement(
                "SELECT TABLE_NAME, COLUMN_NAME, COLUMN_COMMENT FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = ?")) {
                statement.setString(1, name);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        columnComments.put(List.of(name, rs.getString(1), rs.getString(2)), Objects.requireNonNullElse(rs.getString(3), ""));
                    }
                }
            }
            try (PreparedStatement statement = connection.prepareStatement(
                "SELECT ROUTINE_NAME, ROUTINE_TYPE, ROUTINE_COMMENT FROM information_schema.ROUTINES WHERE ROUTINE_SCHEMA = ?")) {
                statement.setString(1, name);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        routineComments.put(List.of(name, rs.getString(1), rs.getString(2)), Objects.requireNonNullElse(rs.getString(3), ""));
                    }
                }
            }
        }
        for (Table table : info.getTables()) {
            String restored = restored(table.getComment(), tableComments.get(List.of(table.getTableSchema(), table.getTableName())));
            if (restored != null) {
                table.setComment(restored);
            }
        }
        for (Column column : info.getColumns()) {
            String restored = restored(column.getComment(), columnComments.get(List.of(column.getTableSchema(), column.getTableName(), column.getColumnName())));
            if (restored != null) {
                column.setComment(restored);
            }
        }
        for (Routine routine : info.getRoutines()) {
            String restored = restored(routine.getComment(), routineComments.get(List.of(routine.getRoutineSchema(), routine.getRoutineName(), routine.getRoutineType().name())));
            if (restored != null) {
                routine.setComment(restored);
            }
        }
    }

    /** The live comment with its whitespace, or {@code null} when the model's comment differs from it in more than whitespace. */
    static @Nullable String restored(@Nullable String modelComment, @Nullable String liveComment)
    {
        if (liveComment == null || liveComment.equals(modelComment)) {
            return null;
        }
        return withSingleSpaces(liveComment).equals(withSingleSpaces(Objects.requireNonNullElse(modelComment, ""))) ? liveComment : null;
    }

    /** Without the whitespace at either end, and with every other run of it as one space. */
    private static String withSingleSpaces(String comment)
    {
        return WHITESPACE.matcher(comment.trim()).replaceAll(" ");
    }
}
