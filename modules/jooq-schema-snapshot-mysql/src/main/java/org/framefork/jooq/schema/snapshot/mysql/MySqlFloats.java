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
 * The precision of {@code float} and {@code double} columns. For one that an expression such as {@code sum(`price`)} created, in a view or in a
 * {@code CREATE TABLE … AS SELECT}, MySQL reports a precision that depends on the expression, while the column's type, which the snapshot holds, is a plain
 * {@code double}. The generated Java does not hold the precision. So the live model gets the precision {@link MySqlDdlReader} gives such a type.
 */
final class MySqlFloats
{

    /** What MySQL reports as the precision of a column declared as {@code float}. */
    static final int FLOAT_PRECISION = 12;
    /** What MySQL reports as the precision of a column declared as {@code double}. */
    static final int DOUBLE_PRECISION = 22;

    private MySqlFloats()
    {
    }

    /** Sets the precision of every column whose type is {@code float} or {@code double} without a length. */
    static void normalizePrecisions(InformationSchema info, Connection connection) throws SQLException
    {
        Map<List<String>, Integer> precisions = new HashMap<>();
        for (var schema : info.getSchemata()) {
            String name = schema.getSchemaName();
            try (PreparedStatement statement = connection.prepareStatement(
                "SELECT TABLE_NAME, COLUMN_NAME, DATA_TYPE FROM information_schema.COLUMNS"
                    + " WHERE TABLE_SCHEMA = ? AND DATA_TYPE IN ('float', 'double') AND COLUMN_TYPE NOT LIKE '%(%'")) {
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
