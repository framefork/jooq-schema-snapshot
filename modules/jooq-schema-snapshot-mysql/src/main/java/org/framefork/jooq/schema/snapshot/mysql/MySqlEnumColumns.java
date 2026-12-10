package org.framefork.jooq.schema.snapshot.mysql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.InformationSchema;

/**
 * Adds the MySQL ENUM literals to an information_schema model that jOOQ's XMLGenerator exported from a live MySQL through MySQLDatabase.
 * XMLGenerator writes an ENUM column as the bare type {@code enum} and loses its literals; this puts the full COLUMN_TYPE and the user
 * type back the way {@link MySqlSnapshotDatabase} reads them, and the way {@link MySqlDdlReader} writes them.
 */
public final class MySqlEnumColumns
{

    private MySqlEnumColumns()
    {
    }

    /** Reads every ENUM column of the model's tables and views from {@code connection} and rewrites it in place. */
    public static void addLiterals(InformationSchema info, Connection connection) throws SQLException
    {
        Map<List<String>, String> columnTypes = new HashMap<>();
        for (var schema : info.getSchemata()) {
            try (PreparedStatement statement = connection.prepareStatement(
                "SELECT TABLE_NAME, COLUMN_NAME, COLUMN_TYPE FROM information_schema.COLUMNS WHERE DATA_TYPE = 'enum' AND TABLE_SCHEMA = ?")) {
                statement.setString(1, schema.getSchemaName());
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        columnTypes.put(List.of(schema.getSchemaName(), rs.getString(1), rs.getString(2)), rs.getString(3));
                    }
                }
            }
        }
        for (Column column : info.getColumns()) {
            String columnType = columnTypes.get(List.of(column.getTableSchema(), column.getTableName(), column.getColumnName()));
            if (columnType == null) {
                continue;
            }
            column.setDataType(columnType);
            column.setUdtSchema(column.getTableSchema());
            column.setUdtName(column.getTableName() + "_" + column.getColumnName());
        }
    }
}
