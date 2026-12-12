package org.framefork.jooq.schema.snapshot.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;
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

    @Test
    void aDomainThatIsNotGeneratedIsNeitherThatNorASchemaWhenTheConfigurationNamesNoSchemas() throws Exception
    {
        String snapshot = """
            -- @not-generated
            CREATE DOMAIN elsewhere.amount AS numeric(5,1) NOT NULL;

            -- @not-generated
            CREATE DOMAIN shop.code AS integer;

            CREATE TABLE shop.orders (
              amount elsewhere.amount
            );
            """;

        Path out = generate(snapshot, new Database());

        assertThat(Files.readString(out.resolve("gen/tables/Orders.java"))).contains("SQLDataType.NUMERIC(5, 1).nullable(false)");
        try (Stream<Path> files = Files.walk(out)) {
            assertThat(files.map(file -> out.relativize(file).toString())).noneMatch(file -> file.contains("elsewhere") || file.endsWith("Domains.java"));
        }
    }

    @Test
    void theViewsAreLeftOutWhenTheConfigurationSaysSo() throws Exception
    {
        String snapshot = """
            CREATE TABLE shop.orders (
              id integer
            );

            -- @column id integer
            CREATE VIEW shop.paid AS
            /* body not dumped */
            SELECT
              NULL::integer AS id
            WHERE false;

            -- @column id integer
            CREATE MATERIALIZED VIEW shop.stored AS
            /* body not dumped */
            SELECT
              NULL::integer AS id
            WHERE false;
            """;

        assertThat(generate(snapshot, new Database()).resolve("gen/tables")).isDirectoryContaining("glob:**/Paid.java").isDirectoryContaining("glob:**/Stored.java");
        assertThat(generate(snapshot, new Database().withProperties(new Property().withKey("includeViews").withValue("false"))).resolve("gen/tables"))
            .isDirectoryContaining("glob:**/Orders.java").isDirectoryNotContaining("glob:**/Paid.java").isDirectoryNotContaining("glob:**/Stored.java");
    }

    @Test
    void aSchemaThatTheSnapshotDoesNotHoldFails()
    {
        assertThatThrownBy(() -> generate(SNAPSHOT, new Database().withInputSchema("Shop")))
            .hasStackTraceContaining("The schema snapshot holds none of the schemas to generate, [Shop]. It holds [other, shop]");
    }

    private String generated(String file) throws Exception
    {
        return Files.readString(generate(SNAPSHOT, new Database().withInputSchema("shop")).resolve(file));
    }

    private Path generate(String snapshot, Database database) throws Exception
    {
        Files.createDirectories(dir.resolve("src/main/jooq"));
        Files.writeString(dir.resolve("src/main/jooq/schema.sql"), snapshot);
        Path out = dir.resolve("java");

        // As a user of jOOQ's own codegen plugins configures it: the class name and the scripts property, nothing else.
        GenerationTool.generate(new Configuration()
            .withBasedir(dir.toString())
            .withLogging(Logging.WARN)
            .withGenerator(new Generator()
                .withDatabase(database
                    .withName(PostgresSnapshotDatabase.class.getName())
                    .withProperties(new Property().withKey("scripts").withValue("src/main/jooq/schema.sql")))
                .withGenerate(new Generate().withRecords(false).withPojos(false).withDaos(false).withGeneratedAnnotation(false))
                .withTarget(new Target().withPackageName("gen").withDirectory(out.toString()))));
        return out;
    }

    @Test
    void theDialectIsFoundByItsIdWithoutTestcontainersOnTheClasspath()
    {
        assertThat(SnapshotDialects.find("postgres")).isInstanceOf(PostgresSnapshotDialect.class)
            .satisfies(dialect -> {
                assertThat(dialect.snapshotDatabaseClass()).isEqualTo(PostgresSnapshotDatabase.class.getName());
                assertThat(dialect.liveDatabaseClass()).isEqualTo(PostgresLiveDatabase.class.getName());
                assertThat(dialect.comparesExportedModels()).isTrue();
            });
    }
}
