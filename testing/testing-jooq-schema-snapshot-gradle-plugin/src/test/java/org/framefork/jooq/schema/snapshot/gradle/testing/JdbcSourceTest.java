package org.framefork.jooq.schema.snapshot.gradle.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.Objects;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * The JDBC source: the test starts a MySQL with the fixture schema itself, and the build under test dumps it by URL, with no Docker and no
 * Testcontainers of its own. Needs Docker for the test's database.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class JdbcSourceTest
{

    private MySQLContainer mysql;

    @TempDir
    Path dir;

    @BeforeAll
    void startTheDatabaseWithTheFixture() throws IOException, SQLException
    {
        mysql = new MySQLContainer(DockerImageName.parse(ConsumerBuild.MYSQL_IMAGE)).withDatabaseName("app");
        mysql.withTmpFs(Map.of("/var/lib/mysql", "rw"));
        mysql.withLabel("purpose", "jooq-schema-snapshot-gradle-plugin-test");
        mysql.start();
        String migration;
        try (InputStream in = Objects.requireNonNull(getClass().getResourceAsStream("/consumer/db/migration/V1__orders.sql"))) {
            migration = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        try (Connection connection = mysql.createConnection(""); Statement statement = connection.createStatement()) {
            for (String sql : migration.split(";\n")) {
                if (!sql.isBlank()) {
                    statement.execute(sql);
                }
            }
        }
    }

    @AfterAll
    void stopTheDatabase()
    {
        if (mysql != null) {
            mysql.stop();
        }
    }

    @Test
    void exportsAndVerifiesWithoutAddingOrLoadingTestcontainers() throws IOException
    {
        ConsumerBuild build = consumer("");

        BuildResult exported = build.build("exportJooqSnapshot", "printDatabaseClasspath", "--info");
        assertThat(exported.task(":exportJooqSnapshot").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        TestcontainersSourceTest.assertSnapshotIsTheFixture(build);
        // The plugin adds no Testcontainers for this source. The worker's class loader also holds the build script's classpath, which has none in
        // this build, so the dump ran without Testcontainers anywhere in reach.
        String classpath = exported.getOutput().lines().filter(line -> line.startsWith("DATABASE CLASSPATH ")).findFirst().orElseThrow();
        assertThat(classpath).contains("mysql-connector-j-", "jooq-schema-snapshot-mysql-").doesNotContain("testcontainers", "flyway", "docker");
        assertThat(exported.getOutput()).contains("[jooq-schema-snapshot] Testcontainers visible to the worker: no");

        // Never up to date and never from the cache: the database's state is no input.
        BuildResult first = build.build("verifyJooqSnapshot", "--build-cache");
        BuildResult second = build.build("verifyJooqSnapshot", "--build-cache");
        assertThat(first.task(":verifyJooqSnapshot").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(second.task(":verifyJooqSnapshot").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(second.getOutput()).contains("the committed snapshot matches the database schema, and the reader reads it as jOOQ reads the database");
    }

    @Test
    void thePasswordFromAnEnvironmentVariableIsReadWhenTheTaskRunsAlsoFromTheConfigurationCache()
    {
        ConsumerBuild build = consumer("");
        String cc = "--configuration-cache";
        String problems = "--configuration-cache-problems=fail";

        BuildResult stored = build.build("exportJooqSnapshot", cc, problems);
        BuildResult reused = build.build("exportJooqSnapshot", cc, problems);
        assertThat(stored.getOutput()).contains("Configuration cache entry stored.");
        assertThat(reused.getOutput()).contains("Reusing configuration cache.");
        assertThat(reused.task(":exportJooqSnapshot").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);

        // The entry is reused, so a wrong password can only reach the task if the variable is read when it runs, not stored with the entry.
        BuildResult wrongPassword = build.environment("SCHEMA_READER_PASSWORD", "wrong").buildAndFail("exportJooqSnapshot", cc, problems);
        assertThat(wrongPassword.getOutput()).contains("Reusing configuration cache.", "Access denied for user '" + mysql.getUsername() + "'");
    }

    @Test
    void migrationsDoNotRunAgainstAnExistingDatabaseUnlessAllowed()
    {
        ConsumerBuild build = consumer("""
            migrations {
                flyway { }
            }
            """);

        BuildResult result = build.buildAndFail("exportJooqSnapshot");

        assertThat(result.getOutput()).contains("The migrations configured in jooqSchemaSnapshot { migrations { } } would run against the existing database " + mysql.getJdbcUrl(),
            "Set jooqSchemaSnapshot { database { jdbc { allowMigrations = true } } } if that is intended");
    }

    private ConsumerBuild consumer(String more)
    {
        return new ConsumerBuild(dir)
            .settings("")
            .buildScript(ConsumerBuild.JOOQ_VERSION, """
                jooqSchemaSnapshot {
                    dialect = "mysql"
                    codegenConfiguration = layout.projectDirectory.file("src/main/jooq/codegen.xml")
                    database {
                        jdbc {
                            url = providers.gradleProperty("schemaUrl")
                            username = "%s"
                            password = providers.environmentVariable("SCHEMA_READER_PASSWORD")
                        }
                    }
                    verify {
                        addToCheck = false
                    }
                    %s
                }

                tasks.register("printDatabaseClasspath") {
                    val files = configurations.named("jooqSchemaSnapshotDatabaseClasspath").map { classpath -> classpath.files.map { it.name }.sorted() }
                    doLast { println("DATABASE CLASSPATH " + files.get()) }
                }
                """.formatted(mysql.getUsername(), more))
            .write("gradle.properties", ConsumerBuild.GRADLE_PROPERTIES + "schemaUrl=" + mysql.getJdbcUrl() + "\n")
            .copy("codegen.xml", "src/main/jooq/codegen.xml")
            .copy("schema.sql", "src/main/jooq/schema.sql")
            .environment("SCHEMA_READER_PASSWORD", mysql.getPassword());
    }

}
