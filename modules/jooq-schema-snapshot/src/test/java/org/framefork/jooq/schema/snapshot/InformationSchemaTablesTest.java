package org.framefork.jooq.schema.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.Objects;
import java.util.SortedMap;
import org.jooq.util.xml.jaxb.CheckConstraint;
import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.Domain;
import org.jooq.util.xml.jaxb.DomainConstraint;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jooq.util.xml.jaxb.KeyColumnUsage;
import org.jooq.util.xml.jaxb.Parameter;
import org.jooq.util.xml.jaxb.ReferentialConstraint;
import org.jooq.util.xml.jaxb.Routine;
import org.jooq.util.xml.jaxb.Sequence;
import org.jooq.util.xml.jaxb.Table;
import org.jooq.util.xml.jaxb.TableConstraint;
import org.jooq.util.xml.jaxb.TableConstraintType;
import org.jooq.util.xml.jaxb.TableType;
import org.jooq.util.xml.jaxb.UserDefinedType;
import org.jooq.util.xml.jaxb.View;
import org.junit.jupiter.api.Test;

class InformationSchemaTablesTest
{

    @Test
    void splitsAModelIntoOnePartPerTableAndViewWithWhatBelongsToIt()
    {
        InformationSchema info = TestModels.orders();
        info.getTables().add(new Table().withTableSchema("app").withTableName("order_items").withTableType(TableType.BASE_TABLE));
        info.getColumns().add(new Column().withTableSchema("app").withTableName("order_items").withColumnName("order_id").withDataType("bigint").withOrdinalPosition(1));
        info.getTableConstraints().add(new TableConstraint().withConstraintSchema("app").withConstraintName("order_items_order")
            .withConstraintType(TableConstraintType.FOREIGN_KEY).withTableSchema("app").withTableName("order_items"));
        info.getKeyColumnUsages().add(new KeyColumnUsage().withConstraintSchema("app").withConstraintName("order_items_order")
            .withTableSchema("app").withTableName("order_items").withColumnName("order_id").withOrdinalPosition(1));
        info.getReferentialConstraints().add(new ReferentialConstraint().withConstraintSchema("app").withConstraintName("order_items_order")
            .withUniqueConstraintSchema("app").withUniqueConstraintName("KEY_orders_PRIMARY"));
        info.getTableConstraints().add(new TableConstraint().withConstraintSchema("app").withConstraintName("order_items_positive")
            .withConstraintType(TableConstraintType.CHECK).withTableSchema("app").withTableName("order_items"));
        info.getCheckConstraints().add(new CheckConstraint().withConstraintSchema("app").withConstraintName("order_items_positive").withCheckClause("(`order_id` > 0)"));
        info.getTables().add(new Table().withTableSchema("app").withTableName("order_totals").withTableType(TableType.VIEW));
        info.getViews().add(new View().withTableSchema("app").withTableName("order_totals").withViewDefinition("select 1"));

        SortedMap<String, InformationSchema> parts = InformationSchemaTables.byTable(info);

        assertThat(parts).containsOnlyKeys(InformationSchemaTables.SCHEMATA, "app.order_items", "app.order_totals", "app.orders");

        InformationSchema orders = parts.get("app.orders");
        assertThat(orders.getColumns()).extracting(Column::getColumnName).containsExactly("id", "status");
        assertThat(orders.getTableConstraints()).extracting(TableConstraint::getConstraintName).containsExactly("KEY_orders_PRIMARY");
        assertThat(orders.getIndexes()).hasSize(1);
        assertThat(orders.getIndexColumnUsages()).hasSize(1);
        assertThat(orders.getReferentialConstraints()).isEmpty();

        InformationSchema items = parts.get("app.order_items");
        assertThat(items.getReferentialConstraints()).extracting(ReferentialConstraint::getConstraintName).containsExactly("order_items_order");
        assertThat(items.getCheckConstraints()).extracting(CheckConstraint::getConstraintName).containsExactly("order_items_positive");
        assertThat(items.getKeyColumnUsages()).hasSize(1);

        assertThat(parts.get("app.order_totals").getViews()).hasSize(1);
        assertThat(parts.get(InformationSchemaTables.SCHEMATA).getSchemata()).hasSize(1);
        assertThat(parts.get(InformationSchemaTables.SCHEMATA).getTables()).isEmpty();
    }

    @Test
    void putsObjectsThatBelongToNoTableIntoKeyedPartsInsteadOfFailing()
    {
        InformationSchema info = TestModels.orders();
        info.getSequences().add(new Sequence().withSequenceSchema("app").withSequenceName("order_numbers").withDataType("bigint"));
        info.getUserDefinedTypes().add(new UserDefinedType().withUserDefinedTypeSchema("app").withUserDefinedTypeName("address"));
        info.getDomains().add(new Domain().withDomainSchema("app").withDomainName("positive_amount").withDataType("numeric"));
        info.getDomainConstraints().add(new DomainConstraint().withConstraintSchema("app").withConstraintName("positive_amount_check")
            .withDomainSchema("app").withDomainName("positive_amount"));
        info.getCheckConstraints().add(new CheckConstraint().withConstraintSchema("app").withConstraintName("positive_amount_check").withCheckClause("VALUE > 0"));

        SortedMap<String, InformationSchema> parts = InformationSchemaTables.byTable(info);

        assertThat(parts).containsOnlyKeys(InformationSchemaTables.SCHEMATA, InformationSchemaTables.SEQUENCES, InformationSchemaTables.TYPES,
            InformationSchemaTables.DOMAINS, "app.orders");
        assertThat(parts.get(InformationSchemaTables.SEQUENCES).getSequences()).hasSize(1);
        assertThat(parts.get(InformationSchemaTables.TYPES).getUserDefinedTypes()).hasSize(1);
        InformationSchema domains = parts.get(InformationSchemaTables.DOMAINS);
        assertThat(domains.getDomains()).hasSize(1);
        assertThat(domains.getDomainConstraints()).hasSize(1);
        assertThat(domains.getCheckConstraints()).extracting(CheckConstraint::getConstraintName).containsExactly("positive_amount_check");
        assertThat(parts.get("app.orders").getCheckConstraints()).isEmpty();
    }

    @Test
    void theRoutinesPartListsOverloadsByTheirSpecificNameWhateverOrderTheyComeIn()
    {
        InformationSchema one = routines("add__1", "add__2");
        InformationSchema other = routines("add__2", "add__1");

        InformationSchema part = Objects.requireNonNull(InformationSchemaTables.byTable(other).get(InformationSchemaTables.ROUTINES));

        assertThat(part.getRoutines()).extracting(Routine::getSpecificName).containsExactly("add__1", "add__2");
        assertThat(part.getParameters()).extracting(Parameter::getSpecificName, Parameter::getOrdinalPosition)
            .containsExactly(tuple("add__1", 1), tuple("add__1", 2), tuple("add__2", 1), tuple("add__2", 2));
        assertThat(InformationSchemaTables.byTableXml(one)).isEqualTo(InformationSchemaTables.byTableXml(other));

        other.getParameters().getFirst().setDataType("text");
        assertThat(InformationSchemaTables.byTableXml(one)).isNotEqualTo(InformationSchemaTables.byTableXml(other));
        assertThat(InformationSchemaTables.byTable(TestModels.orders())).doesNotContainKey(InformationSchemaTables.ROUTINES);
    }

    private static InformationSchema routines(String... specificNames)
    {
        InformationSchema info = TestModels.orders();
        for (String specificName : specificNames) {
            info.getRoutines().add(new Routine().withSpecificSchema("app").withSpecificName(specificName).withRoutineSchema("app").withRoutineName("add"));
            info.getParameters().add(new Parameter().withSpecificSchema("app").withSpecificName(specificName).withOrdinalPosition(2).withDataType("int"));
            info.getParameters().add(new Parameter().withSpecificSchema("app").withSpecificName(specificName).withOrdinalPosition(1).withDataType("int"));
        }
        return info;
    }

    @Test
    void comparesEqualModelsEqualAsXml()
    {
        assertThat(InformationSchemaTables.byTableXml(TestModels.orders())).isEqualTo(InformationSchemaTables.byTableXml(TestModels.orders()));
        assertThat(InformationSchemaTables.byTableXml(TestModels.orders()).get("app.orders")).contains("<table_name>orders</table_name>");
    }

}
