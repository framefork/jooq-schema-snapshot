package org.framefork.jooq.schema.snapshot.mysql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jooq.util.xml.jaxb.Routine;
import org.jooq.util.xml.jaxb.Table;
import org.jspecify.annotations.Nullable;

/**
 * Puts back the leading and trailing whitespace of table, column and routine comments in an information_schema model that jOOQ's XMLGenerator exported
 * from a live MySQL. MySQLDatabase reads the comments verbatim and XMLGenerator writes them verbatim, but jOOQ's {@code MiniJAXB.unmarshal} reads
 * every comment back through {@code StringAdapter}, which calls {@link String#trim()}. The generated Java keeps the whitespace, and so does
 * {@link MySqlDdlReader}; this makes the live model keep it too.
 *
 * <p>A comment is only replaced when the live model holds exactly the trimmed {@code information_schema} value, so anything else jOOQ does to a
 * comment still shows in the drift check.
 */
public final class MySqlLiveComments
{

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

    /** The live comment with its whitespace, or {@code null} when the model's comment is not just its trimmed form. */
    static @Nullable String restored(@Nullable String modelComment, @Nullable String liveComment)
    {
        if (liveComment == null || liveComment.equals(modelComment)) {
            return null;
        }
        return liveComment.trim().equals(Objects.requireNonNullElse(modelComment, "")) ? liveComment : null;
    }
}
