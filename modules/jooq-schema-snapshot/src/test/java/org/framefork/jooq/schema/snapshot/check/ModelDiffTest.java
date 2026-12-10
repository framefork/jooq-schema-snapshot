package org.framefork.jooq.schema.snapshot.check;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.framefork.jooq.schema.snapshot.InformationSchemaTables;
import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jooq.util.xml.jaxb.Schema;
import org.jooq.util.xml.jaxb.Table;
import org.jooq.util.xml.jaxb.TableType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ModelDiffTest
{

    @TempDir
    Path tempDir;

    @Test
    void equalModelsDoNotDiffer() throws Exception
    {
        ModelDiff diff = ModelDiff.compare(model(), model());

        assertThat(diff.isEmpty()).isTrue();
        diff.write(tempDir.resolve("model"));
        assertThat(tempDir.resolve("model")).doesNotExist();
    }

    @Test
    void namesTheDifferingTablesAndWritesBothSidesOfEach() throws Exception
    {
        InformationSchema reader = model();
        InformationSchema live = model();
        live.getColumns().getFirst().withDataType("double").withNumericPrecision(22);
        live.getTables().add(new Table().withTableSchema("app").withTableName("only_live").withTableType(TableType.BASE_TABLE));

        ModelDiff diff = ModelDiff.compare(reader, live);

        assertThat(diff.differentParts()).containsExactly("app.measurements", "app.only_live");
        assertThat(diff.readerXml()).containsOnlyKeys("app.measurements");
        assertThat(diff.liveXml()).containsOnlyKeys("app.measurements", "app.only_live");

        Path directory = tempDir.resolve("reader-check/model");
        diff.write(directory);
        assertThat(directory.resolve("reader/app.measurements.xml")).content().contains("<data_type>double</data_type>").doesNotContain("22");
        assertThat(directory.resolve("live/app.measurements.xml")).content().contains("<numeric_precision>22</numeric_precision>");
        assertThat(directory.resolve("live/app.only_live.xml")).isRegularFile();
        assertThat(directory.resolve("reader/app.only_live.xml")).doesNotExist();
        assertThat(DriftMessages.writtenSides(tempDir.resolve("reader-check"))).containsExactly("model/reader", "model/live");
    }

    @Test
    void comparesTheSchemataToo()
    {
        InformationSchema live = model();
        live.getSchemata().add(new Schema().withSchemaName("reporting"));

        assertThat(ModelDiff.compare(model(), live).differentParts()).containsExactly(InformationSchemaTables.SCHEMATA);
    }

    private static InformationSchema model()
    {
        InformationSchema info = new InformationSchema();
        info.getSchemata().add(new Schema().withSchemaName("app"));
        info.getTables().add(new Table().withTableSchema("app").withTableName("measurements").withTableType(TableType.BASE_TABLE));
        info.getColumns().add(new Column().withTableSchema("app").withTableName("measurements").withColumnName("value").withDataType("double").withOrdinalPosition(1));
        return info;
    }

}
