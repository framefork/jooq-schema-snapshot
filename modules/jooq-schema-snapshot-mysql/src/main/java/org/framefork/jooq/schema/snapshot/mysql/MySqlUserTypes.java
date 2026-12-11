package org.framefork.jooq.schema.snapshot.mysql;

import java.util.Set;
import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.InformationSchema;

/**
 * The column types jOOQ has no type of its own for. MySQLDatabase gives every column the user type {@code <table>_<column>}, which jOOQ generates as the
 * name of such a type. jOOQ's XMLGenerator does not export it.
 */
final class MySqlUserTypes
{

    private static final Set<String> TYPES = Set.of("point", "linestring", "polygon", "multipoint", "multilinestring", "multipolygon", "geomcollection", "vector");

    private MySqlUserTypes()
    {
    }

    /** Sets the user type of the column when its type needs one. */
    static void addTo(Column column)
    {
        if (TYPES.contains(column.getDataType())) {
            column.withUdtSchema(column.getTableSchema()).withUdtName(column.getTableName() + "_" + column.getColumnName());
        }
    }

    /** Sets the user types of every column that needs one. */
    static void addTo(InformationSchema info)
    {
        info.getColumns().forEach(MySqlUserTypes::addTo);
    }
}
