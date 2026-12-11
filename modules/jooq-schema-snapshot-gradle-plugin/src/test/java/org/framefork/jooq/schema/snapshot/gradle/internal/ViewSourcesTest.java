package org.framefork.jooq.schema.snapshot.gradle.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.jooq.util.xml.jaxb.InformationSchema;
import org.jooq.util.xml.jaxb.Table;
import org.jooq.util.xml.jaxb.TableType;
import org.jooq.util.xml.jaxb.View;
import org.junit.jupiter.api.Test;

class ViewSourcesTest
{

    @Test
    void aViewWithoutADefinitionIsMissingItsSource()
    {
        InformationSchema model = new InformationSchema().withTables(table("orders", TableType.BASE_TABLE), table("totals", TableType.VIEW));
        assertThat(ViewSources.missing(model)).as("no view element").isTrue();

        View view = new View().withTableSchema("app").withTableName("totals");
        model.getViews().add(view);
        assertThat(ViewSources.missing(model)).as("no definition").isTrue();
        view.setViewDefinition(" ");
        assertThat(ViewSources.missing(model)).as("a blank definition").isTrue();
        view.setViewDefinition("select 1");
        assertThat(ViewSources.missing(model)).isFalse();

        model.getTables().add(table("daily", TableType.MATERIALIZED_VIEW));
        assertThat(ViewSources.missing(model)).as("one of two views").isTrue();
    }

    @Test
    void aModelWithoutViewsMissesNothing()
    {
        assertThat(ViewSources.missing(new InformationSchema().withTables(table("orders", TableType.BASE_TABLE)))).isFalse();
    }

    @Test
    void removingTheSourcesKeepsTheViews()
    {
        InformationSchema model = new InformationSchema().withTables(table("totals", TableType.VIEW))
            .withViews(new View().withTableSchema("app").withTableName("totals").withViewDefinition("select 1"));

        ViewSources.remove(model);

        assertThat(model.getViews()).isEmpty();
        assertThat(model.getTables()).hasSize(1);
    }

    private static Table table(String name, TableType type)
    {
        return new Table().withTableSchema("app").withTableName(name).withTableType(type);
    }

}
