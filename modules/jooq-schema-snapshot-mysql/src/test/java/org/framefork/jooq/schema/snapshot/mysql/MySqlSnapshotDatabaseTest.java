package org.framefork.jooq.schema.snapshot.mysql;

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
