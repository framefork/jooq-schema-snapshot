package org.framefork.jooq.schema.snapshot;

import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.Index;
import org.jooq.util.xml.jaxb.IndexColumnUsage;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jooq.util.xml.jaxb.KeyColumnUsage;
import org.jooq.util.xml.jaxb.Schema;
import org.jooq.util.xml.jaxb.Table;
import org.jooq.util.xml.jaxb.TableConstraint;
import org.jooq.util.xml.jaxb.TableConstraintType;
import org.jooq.util.xml.jaxb.TableType;

/** Hand-built jOOQ information_schema models for the tests. */
final class TestModels
{

    private TestModels()
    {
    }

    /** Schema {@code app} with table {@code orders}: a primary key on {@code id} and an index on {@code status}. */
    static InformationSchema orders()
    {
        InformationSchema info = new InformationSchema();
        info.getSchemata().add(new Schema().withSchemaName("app"));
        info.getTables().add(new Table().withTableSchema("app").withTableName("orders").withTableType(TableType.BASE_TABLE));
        info.getColumns().add(new Column().withTableSchema("app").withTableName("orders").withColumnName("id")
            .withDataType("bigint").withNumericPrecision(19).withOrdinalPosition(1).withIsNullable(false));
        info.getColumns().add(new Column().withTableSchema("app").withTableName("orders").withColumnName("status")
            .withDataType("varchar").withCharacterMaximumLength(20).withOrdinalPosition(2).withIsNullable(true));
        info.getTableConstraints().add(new TableConstraint().withConstraintSchema("app").withConstraintName("KEY_orders_PRIMARY")
            .withConstraintType(TableConstraintType.PRIMARY_KEY).withTableSchema("app").withTableName("orders"));
        info.getKeyColumnUsages().add(new KeyColumnUsage().withConstraintSchema("app").withConstraintName("KEY_orders_PRIMARY")
            .withTableSchema("app").withTableName("orders").withColumnName("id").withOrdinalPosition(1));
        info.getIndexes().add(new Index().withIndexSchema("app").withIndexName("orders_status").withTableSchema("app").withTableName("orders").withIsUnique(false));
        info.getIndexColumnUsages().add(new IndexColumnUsage().withIndexSchema("app").withIndexName("orders_status")
            .withTableSchema("app").withTableName("orders").withColumnName("status").withOrdinalPosition(1).withIsDescending(false));
        return info;
    }

}
