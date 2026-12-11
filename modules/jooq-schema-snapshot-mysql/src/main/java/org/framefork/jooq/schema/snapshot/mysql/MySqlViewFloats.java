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
 * The precision of the {@code float} and {@code double} columns of views. For a computed one, such as {@code sum(`price`)}, MySQL reports a precision
 * that depends on the expression, while the column's type, which a view column header holds, is a plain {@code double}. The generated Java does not hold
 * the precision. So the live model gets the precision {@link MySqlDdlReader} gives such a type.
 */
final class MySqlViewFloats
{

    /** What MySQL reports as the precision of a table's {@code float} column without a length. */
    static final int FLOAT_PRECISION = 12;
    /** What MySQL reports as the precision of a table's {@code double} column without a length. */
    static final int DOUBLE_PRECISION = 22;

    private MySqlViewFloats()
    {
    }

    /** Sets the precision of every view column whose type is {@code float} or {@code double} without a length. */
    static void normalizePrecisions(InformationSchema info, Connection connection) throws SQLException
    {
        Map<List<String>, Integer> precisions = new HashMap<>();
        for (var schema : info.getSchemata()) {
            String name = schema.getSchemaName();
            try (PreparedStatement statement = connection.prepareStatement(
                "SELECT c.TABLE_NAME, c.COLUMN_NAME, c.DATA_TYPE FROM information_schema.COLUMNS c"
                    + " JOIN information_schema.TABLES t ON t.TABLE_SCHEMA = c.TABLE_SCHEMA AND t.TABLE_NAME = c.TABLE_NAME"
                    + " WHERE c.TABLE_SCHEMA = ? AND t.TABLE_TYPE = 'VIEW' AND c.DATA_TYPE IN ('float', 'double') AND c.COLUMN_TYPE NOT LIKE '%(%'")) {
                statement.setString(1, name);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        precisions.put(List.of(name, rs.getString(1), rs.getString(2)), "float".equals(rs.getString(3)) ? FLOAT_PRECISION : DOUBLE_PRECISION);
                    }
                }
            }
        }
        for (Column column : info.getColumns()) {
            Integer precision = precisions.get(List.of(column.getTableSchema(), column.getTableName(), column.getColumnName()));
            if (precision != null) {
                column.setNumericPrecision(precision);
            }
        }
    }
}
