package org.framefork.jooq.schema.snapshot.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.framefork.jooq.schema.snapshot.SnapshotDialects;
import org.framefork.jooq.schema.snapshot.SnapshotException;
import org.jooq.codegen.GenerationTool;
import org.jooq.meta.jaxb.Configuration;
import org.jooq.meta.jaxb.Database;
import org.jooq.meta.jaxb.Generate;
import org.jooq.meta.jaxb.Generator;
import org.jooq.meta.jaxb.Logging;
import org.jooq.meta.jaxb.Property;
import org.jooq.meta.jaxb.SchemaMappingType;
import org.jooq.meta.jaxb.Target;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MySqlSnapshotDatabaseTest
{

    @TempDir
    Path dir;

    @Test
    void generatesTheJavaEnumOfAnEnumColumnFromTheSnapshotInTheScriptsProperty() throws Exception
    {
        Files.createDirectories(dir.resolve("src/main/jooq"));
        Files.writeString(dir.resolve("src/main/jooq/schema.sql"), """
            CREATE TABLE `shop`.`orders` (
              `id` bigint unsigned NOT NULL AUTO_INCREMENT,
              `state` enum('NEW','SENT') NOT NULL DEFAULT 'NEW',
              PRIMARY KEY (`id`)
            ) ENGINE=InnoDB;
            """);
        Path out = dir.resolve("java");

        // As a user of jOOQ's own codegen plugins configures it: the class name and the scripts property, nothing else.
        GenerationTool.generate(new Configuration()
            .withBasedir(dir.toString())
            .withLogging(Logging.WARN)
            .withGenerator(new Generator()
                .withDatabase(new Database()
                    .withName(MySqlSnapshotDatabase.class.getName())
                    .withProperties(new Property().withKey("scripts").withValue("src/main/jooq/schema.sql"))
                    .withInputSchema("shop"))
                .withGenerate(new Generate().withRecords(false).withPojos(false).withDaos(false).withGeneratedAnnotation(false))
                .withTarget(new Target().withPackageName("gen").withDirectory(out.toString()))));

        Path enumClass = out.resolve("gen/enums/OrdersState.java");
        assertThat(enumClass).exists();
        assertThat(Files.readString(enumClass)).contains("NEW(\"NEW\")", "SENT(\"SENT\")");
        assertThat(Files.readString(out.resolve("gen/tables/Orders.java"))).contains("OrdersState> STATE");
    }

    /** A table, a view the reader cannot type, a view over that view, and a view it can type. */
    private static final String UNTYPED_VIEWS = """
        CREATE TABLE `shop`.`orders` (
          `id` bigint unsigned NOT NULL AUTO_INCREMENT,
          PRIMARY KEY (`id`)
        ) ENGINE=InnoDB;

        CREATE VIEW `shop`.`busy` AS select count(0) AS `n` from `shop`.`orders`;

        CREATE VIEW `shop`.`busy_too` AS select `shop`.`busy`.`n` AS `n` from `shop`.`busy`;

        CREATE VIEW `shop`.`order_ids` AS select `shop`.`orders`.`id` AS `id` from `shop`.`orders`;
        """;

    @Test
    void aViewWithoutColumnTypesThatJooqLeavesOutDoesNotFailTheGeneration() throws Exception
    {
        Path out = generate(UNTYPED_VIEWS, new Database().withExcludes("shop\\.busy.*"));

        assertThat(out.resolve("gen/tables/Orders.java")).exists();
        assertThat(out.resolve("gen/tables/OrderIds.java")).exists();
        assertThat(out.resolve("gen/tables/Busy.java")).doesNotExist();

        // What the includes do not name, and what another schema holds, is left out as well.
        assertThat(generate(UNTYPED_VIEWS, new Database().withIncludes("orders|order_ids")).resolve("gen/tables/OrderIds.java")).exists();
        assertThat(generate(UNTYPED_VIEWS.replace("VIEW `shop`", "VIEW `other`"), new Database()).resolve("gen/tables/Orders.java")).exists();
        assertThat(generate(UNTYPED_VIEWS, new Database().withIncludeTables(false)).resolve("gen/tables")).doesNotExist();
    }

    @Test
    void theGenerationFailsOnceNamingEveryViewWithoutColumnTypesThatJooqWouldGenerate()
    {
        assertThatThrownBy(() -> generate(UNTYPED_VIEWS, new Database()))
            .rootCause()
            .isInstanceOf(SnapshotException.class)
            .hasMessageContaining("  shop.busy (schema.sql:6): it is not a plain projection of one table\n")
            .hasMessageContaining("  shop.busy_too (schema.sql:8): its source shop.busy is a view\n")
            .hasMessageContaining("<excludes>")
            .hasMessageContaining("generateViews = false")
            .hasMessageContaining("includeViews")
            .hasMessageContaining("-- @column ")
            .hasMessageContaining("exportJooqSnapshot")
            .message().doesNotContain("order_ids");

        assertThatThrownBy(() -> generate(UNTYPED_VIEWS, new Database().withExcludes("busy")))
            .rootCause()
            .isInstanceOf(SnapshotException.class)
            .hasMessageContaining("  shop.busy_too (schema.sql:8)")
            .message().doesNotContain("  shop.busy (");
    }

    @Test
    void thePropertyIncludeViewsLeavesOutEveryView() throws Exception
    {
        Path out = generate(UNTYPED_VIEWS, new Database().withProperties(new Property().withKey("includeViews").withValue("false")));

        assertThat(out.resolve("gen/tables/Orders.java")).exists();
        assertThat(out.resolve("gen/tables/OrderIds.java")).doesNotExist();
        assertThat(out.resolve("gen/tables/Busy.java")).doesNotExist();

        assertThatThrownBy(() -> generate(UNTYPED_VIEWS, new Database().withProperties(new Property().withKey("includeViews").withValue("no"))))
            .rootCause()
            .isInstanceOf(SnapshotException.class)
            .hasMessageContaining("includeViews");
    }

    @Test
    void aSnapshotWithNoneOfTheSchemasToGenerateFails() throws Exception
    {
        assertThatThrownBy(() -> generate(UNTYPED_VIEWS.replace("`shop`", "`store`"), new Database()))
            .rootCause()
            .isInstanceOf(SnapshotException.class)
            .hasMessage("The schema snapshot holds none of the schemas to generate, [shop]. It holds [store]. Schema names are case-sensitive.");

        assertThat(generate(UNTYPED_VIEWS, new Database().withExcludes("shop\\.busy.*").withSchemata(new SchemaMappingType().withInputSchema("shop"), new SchemaMappingType().withInputSchema("none")))
            .resolve("gen/tables/Orders.java")).exists();
    }

    @Test
    void theDumpsInADirectoryEachNameTheirSchema() throws Exception
    {
        Path scripts = Files.createDirectories(dir.resolve("dumps"));
        for (String schema : List.of("shop", "audit")) {
            Files.writeString(scripts.resolve(schema + ".sql"), """
                -- MySQL dump 10.13  Distrib 9.7.4, for Linux (x86_64)
                --
                -- Host: localhost    Database: %1$s

                DROP TABLE IF EXISTS `%1$s_notes`;
                CREATE TABLE `%1$s_notes` (
                  `id` int NOT NULL
                ) ENGINE=InnoDB;

                -- Dump completed on 2026-12-11  9:18:03
                """.formatted(schema));
        }

        Path both = generate("", new Database().withSchemata(new SchemaMappingType().withInputSchema("shop"), new SchemaMappingType().withInputSchema("audit")), "../dumps");
        assertThat(both.resolve("gen/shop/tables/ShopNotes.java")).exists();
        assertThat(both.resolve("gen/audit/tables/AuditNotes.java")).exists();
        Path one = generate("", new Database().withProperties(new Property().withKey("defaultSchema").withValue("shop")), "../dumps");
        assertThat(one.resolve("gen/tables/ShopNotes.java")).exists();
        assertThat(one.resolve("gen/tables/AuditNotes.java")).doesNotExist();

        assertThatThrownBy(() -> generate("", new Database().withInputSchema("Shop"), "../dumps"))
            .rootCause()
            .isInstanceOf(SnapshotException.class)
            .hasMessageStartingWith("The schema snapshot holds none of the schemas to generate, [Shop]. It holds [audit, shop]. Schema names are case-sensitive. The file itself names them,")
            .hasMessageContaining("outputSchema");
    }

    /** Generates the snapshot's schema {@code shop} and returns the directory of the generated code. */
    private Path generate(String snapshot, Database database) throws Exception
    {
        return generate(snapshot, database, "schema.sql");
    }

    private Path generate(String snapshot, Database database, String scripts) throws Exception
    {
        Path run = Files.createTempDirectory(dir, "run");
        Files.writeString(run.resolve("schema.sql"), snapshot);
        if (database.getSchemata().isEmpty() && database.getInputSchema().isEmpty()) {
            database.setInputSchema("shop");
        }
        database.withName(MySqlSnapshotDatabase.class.getName())
            .getProperties().add(new Property().withKey("scripts").withValue(scripts));
        GenerationTool.generate(new Configuration()
            .withBasedir(run.toString())
            .withLogging(Logging.WARN)
            .withGenerator(new Generator()
                .withDatabase(database)
                .withTarget(new Target().withPackageName("gen").withDirectory(run.resolve("java").toString()))));
        return run.resolve("java");
    }

    @Test
    void theDialectIsFoundByItsIdWithoutTestcontainersOnTheClasspath()
    {
        assertThat(SnapshotDialects.find("mysql")).isInstanceOf(MySqlSnapshotDialect.class)
            .satisfies(dialect -> {
                assertThat(dialect.snapshotDatabaseClass()).isEqualTo(MySqlSnapshotDatabase.class.getName());
                assertThat(dialect.liveDatabaseClass()).isEqualTo("org.jooq.meta.mysql.MySQLDatabase");
            });
    }
}
