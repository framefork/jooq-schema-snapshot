package org.framefork.jooq.schema.snapshot.postgres;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.framefork.jooq.schema.snapshot.SnapshotDialects;
import org.jooq.codegen.GenerationTool;
import org.jooq.meta.jaxb.Configuration;
import org.jooq.meta.jaxb.Database;
import org.jooq.meta.jaxb.Generate;
import org.jooq.meta.jaxb.Generator;
import org.jooq.meta.jaxb.Logging;
import org.jooq.meta.jaxb.Property;
import org.jooq.meta.jaxb.Target;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PostgresSnapshotDatabaseTest
{

    private static final String SNAPSHOT = """
        CREATE TABLE other.customer (
          id integer NOT NULL,
          CONSTRAINT customer_pkey PRIMARY KEY (id)
        );

        CREATE TABLE shop.customer (
          id integer NOT NULL,
          CONSTRAINT customer_pkey PRIMARY KEY (id)
        );

        CREATE TABLE shop.orders (
          id bigint GENERATED ALWAYS AS IDENTITY NOT NULL,
          customer_id integer,
          other_id integer,
          CONSTRAINT orders_pkey PRIMARY KEY (id),
          CONSTRAINT to_customer FOREIGN KEY (customer_id) REFERENCES shop.customer(id),
          CONSTRAINT to_other FOREIGN KEY (other_id) REFERENCES other.customer(id)
        );
        """;

    @TempDir
    Path dir;

    @Test
    void generatesTheTablesOfTheSnapshotInTheScriptsProperty() throws Exception
    {
        assertThat(generated("gen/tables/Orders.java")).contains("SQLDataType.BIGINT.nullable(false).generatedAlwaysAsIdentity()");
    }

    @Test
    void aForeignKeyToASchemaThatIsNotGeneratedIsNoneToATableOfTheSameName() throws Exception
    {
        assertThat(generated("gen/Keys.java")).contains("ORDERS__TO_CUSTOMER =").doesNotContain("ORDERS__TO_OTHER");
    }

    private String generated(String file) throws Exception
    {
        Files.createDirectories(dir.resolve("src/main/jooq"));
        Files.writeString(dir.resolve("src/main/jooq/schema.sql"), SNAPSHOT);
        Path out = dir.resolve("java");

        // As a user of jOOQ's own codegen plugins configures it: the class name and the scripts property, nothing else.
        GenerationTool.generate(new Configuration()
            .withBasedir(dir.toString())
            .withLogging(Logging.WARN)
            .withGenerator(new Generator()
                .withDatabase(new Database()
                    .withName(PostgresSnapshotDatabase.class.getName())
                    .withProperties(new Property().withKey("scripts").withValue("src/main/jooq/schema.sql"))
                    .withInputSchema("shop"))
                .withGenerate(new Generate().withRecords(false).withPojos(false).withDaos(false).withGeneratedAnnotation(false))
                .withTarget(new Target().withPackageName("gen").withDirectory(out.toString()))));
        return Files.readString(out.resolve(file));
    }

    @Test
    void theDialectIsFoundByItsIdWithoutTestcontainersOnTheClasspath()
    {
        assertThat(SnapshotDialects.find("postgres")).isInstanceOf(PostgresSnapshotDialect.class)
            .satisfies(dialect -> {
                assertThat(dialect.snapshotDatabaseClass()).isEqualTo(PostgresSnapshotDatabase.class.getName());
                assertThat(dialect.liveDatabaseClass()).isEqualTo("org.jooq.meta.postgres.PostgresDatabase");
                assertThat(dialect.comparesExportedModels()).isTrue();
            });
    }
}
