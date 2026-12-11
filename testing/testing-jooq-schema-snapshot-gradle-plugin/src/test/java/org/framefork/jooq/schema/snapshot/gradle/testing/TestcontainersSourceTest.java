package org.framefork.jooq.schema.snapshot.gradle.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Export and verify with the Testcontainers source: every build under test starts a MySQL container. Needs Docker. */
class TestcontainersSourceTest
{

    @TempDir
    Path dir;

    @Test
    void exportsThenVerifiesThenTakesTheVerificationFromTheCacheThenFindsTheSnapshotStale(@TempDir Path cache) throws IOException
    {
        // A build cache of this test's own, so an earlier run's cached result does not stand in for this run's first verification.
        ConsumerBuild build = flywayConsumer("mysql", "").settings("""
            buildCache {
                local {
                    directory = file("%s")
                }
            }
            """.formatted(cache.toString().replace('\\', '/')));
        String cc = "--configuration-cache";
        String problems = "--configuration-cache-problems=fail";

        BuildResult exported = build.build("exportJooqSnapshot", cc, problems);
        assertThat(exported.task(":exportJooqSnapshot").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(exported.getOutput()).contains("Configuration cache entry stored.", "[jooq-schema-snapshot] Flyway applied 1 migrations");
        assertSnapshotIsTheFixture(build);

        BuildResult verified = build.build("verifyJooqSnapshot", cc, problems, "--build-cache");
        assertThat(verified.task(":verifyJooqSnapshot").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(verified.getOutput()).contains("the committed snapshot matches the schema the migrations produce, and the reader reads it as jOOQ reads the database");
        assertThat(build.read("build/jooq-schema-snapshot/schema.sql")).isEqualTo(build.read("src/main/jooq/schema.sql"));
        assertThat(build.exists("build/jooq-schema-snapshot/reader-check")).as("removed when the reader matches").isFalse();

        BuildResult reused = build.build("verifyJooqSnapshot", cc, problems, "--build-cache");
        assertThat(reused.getOutput()).contains("Reusing configuration cache.");
        assertThat(reused.task(":verifyJooqSnapshot").getOutcome()).isEqualTo(TaskOutcome.UP_TO_DATE);

        // Without its output, the verification is not up to date any more, and the build cache has it: no container starts.
        deleteRecursively(build.dir.resolve("build/jooq-schema-snapshot"));
        BuildResult cached = build.build("verifyJooqSnapshot", cc, problems, "--build-cache");
        assertThat(cached.task(":verifyJooqSnapshot").getOutcome()).isEqualTo(TaskOutcome.FROM_CACHE);
        assertThat(cached.getOutput()).doesNotContain("[jooq-schema-snapshot] " + ConsumerBuild.MYSQL_IMAGE + " started");
        assertThat(build.read("build/jooq-schema-snapshot/schema.sql")).isEqualTo(build.read("src/main/jooq/schema.sql"));

        build.write("src/main/resources/db/migration/V2__notes.sql", """
            ALTER TABLE orders ADD COLUMN note varchar(200) DEFAULT NULL;

            CREATE TABLE notes (
              id bigint unsigned NOT NULL AUTO_INCREMENT,
              PRIMARY KEY (id)
            );
            """);
        BuildResult stale = build.buildAndFail("verifyJooqSnapshot", cc, problems, "--build-cache");
        assertThat(stale.getOutput()).contains(
            "The committed jOOQ schema snapshot does not match the schema the migrations produce.",
            "  changed: app.orders",
            "  missing: app.notes",
            "Run:  ./gradlew :exportJooqSnapshot",
            "and commit src/main/jooq/schema.sql. The expected file is build/jooq-schema-snapshot/schema.sql.");
        assertThat(stale.getOutput()).doesNotContain("The reader rules have drifted");
    }

    @Test
    void flywayRunsOnlyTheGivenLocationsNotTheDefaultOne() throws IOException
    {
        // Since Gradle 8.7, from() on a file collection that holds only its convention adds to it; the plugin therefore sets no convention.
        ConsumerBuild build = new ConsumerBuild(dir).settings("").buildScript(ConsumerBuild.JOOQ_VERSION, """
                jooqSchemaSnapshot {
                    dialect = "mysql"
                    database {
                        testcontainers {
                            image = "%s"
                            databaseName = "app"
                        }
                    }
                    migrations {
                        flyway {
                            locations.from(layout.projectDirectory.dir("db/flyway"))
                        }
                    }
                    dump {
                        excludes = listOf("app\\\\.flyway_schema_history")
                    }
                }
                """.formatted(ConsumerBuild.MYSQL_IMAGE))
            .copy("db/migration/V1__orders.sql", "db/flyway/V1__orders.sql")
            .write("src/main/resources/db/migration/V2__decoy.sql", "CREATE TABLE decoy (id int NOT NULL, PRIMARY KEY (id));\n");

        build.build("exportJooqSnapshot");

        assertSnapshotIsTheFixture(build);
    }

    @Test
    void aFlywayLocationThatDoesNotExistFailsTheExport()
    {
        ConsumerBuild build = flywayConsumer("mysql", "flyway { locations.from(\"src/main/resources/db/migration\", \"db/mistyped\") }");
        String committed = build.read("src/main/jooq/schema.sql");

        BuildResult result = build.buildAndFail("exportJooqSnapshot");

        assertThat(result.getOutput()).contains("Failed to find filesystem location: " + build.dir.resolve("db/mistyped"));
        assertThat(build.read("src/main/jooq/schema.sql")).isEqualTo(committed);
    }

    @Test
    void aFlywayPropertyAllowsALocationThatDoesNotExist() throws IOException
    {
        ConsumerBuild build = flywayConsumer("mysql", """
            flyway {
                locations.from("src/main/resources/db/migration", "db/mistyped")
                properties.put("flyway.failOnMissingLocations", "false")
            }
            """);

        build.build("exportJooqSnapshot");

        assertSnapshotIsTheFixture(build);
    }

    @Test
    void runsTheSqlScriptsAfterFlyway()
    {
        ConsumerBuild build = flywayConsumer("mysql", "sqlScripts { scripts.from(layout.projectDirectory.dir(\"db/after\")) }");
        build.copy("db/after/01_audit.sql", "db/after/01_audit.sql");

        BuildResult result = build.build("exportJooqSnapshot");

        assertThat(result.getOutput()).contains("[jooq-schema-snapshot] ran 1 SQL scripts");
        assertThat(build.read("src/main/jooq/schema.sql")).contains("CREATE TABLE `app`.`audit_archive`", "CREATE TABLE `app`.`audit_log`", "CREATE TABLE `app`.`orders`");
    }

    @Test
    void aMigrationRunnerThatIsOnlyOnTheBuildScriptClasspathRuns()
    {
        ConsumerBuild build = flywayConsumer("mysql", "custom { runnerClass = \"com.example.NotesRunner\" }");
        build.write("buildSrc/build.gradle.kts", """
                plugins {
                    `java-library`
                }

                repositories {
                %s}

                dependencies {
                    compileOnly("org.framefork:jooq-schema-snapshot:%s")
                }
                """.formatted(ConsumerBuild.repositories(), ConsumerBuild.PLUGIN_VERSION))
            .write("buildSrc/src/main/java/com/example/NotesRunner.java", """
                package com.example;

                import java.sql.Connection;
                import java.sql.DriverManager;
                import java.sql.Statement;
                import java.util.Map;
                import org.framefork.jooq.schema.snapshot.migration.MigrationRunner;
                import org.framefork.jooq.schema.snapshot.migration.MigrationTarget;

                public class NotesRunner implements MigrationRunner {
                    @Override
                    public void migrate(MigrationTarget target, Map<String, String> properties) throws Exception {
                        try (Connection connection = DriverManager.getConnection(target.jdbcUrl(), target.username(), target.password()); Statement statement = connection.createStatement()) {
                            statement.execute("CREATE TABLE notes (id bigint unsigned NOT NULL, PRIMARY KEY (id))");
                        }
                    }
                }
                """);

        build.build("exportJooqSnapshot");
        assertThat(build.read("src/main/jooq/schema.sql")).contains("CREATE TABLE `app`.`notes`", "CREATE TABLE `app`.`orders`");

        // In the same daemon, which the first run's driver was registered in.
        build.build("verifyJooqSnapshot");
    }

    @Test
    void withoutMigrationsAnEmptyDatabaseFailsTheDump()
    {
        ConsumerBuild build = new ConsumerBuild(dir).settings("").buildScript(ConsumerBuild.JOOQ_VERSION, """
            jooqSchemaSnapshot {
                dialect = "mysql"
                database {
                    testcontainers {
                        image = "%s"
                    }
                }
            }
            """.formatted(ConsumerBuild.MYSQL_IMAGE));

        BuildResult result = build.buildAndFail("exportJooqSnapshot");

        assertThat(result.getOutput()).contains("The dump of the container " + ConsumerBuild.MYSQL_IMAGE + " holds no objects in the schemas [test]",
            "Configure jooqSchemaSnapshot { migrations { } } that create the schema");
        assertThat(build.exists("src/main/jooq/schema.sql")).isFalse();
    }

    @Test
    void routinesVerifyInEveryModeAndWhateverTheGeneratorConfigurationSaysOfThem()
    {
        ConsumerBuild build = routineConsumer();

        // Signatures, with the routine classes generated.
        build.build("exportJooqSnapshot");
        assertThat(build.read("src/main/jooq/schema.sql")).contains("CREATE FUNCTION `app`.`discount`(\n  `rate` decimal(5,2)\n)", "CREATE PROCEDURE `app`.`close_order`(")
            .doesNotContain("rate * 2", "closing");
        build.build("verifyJooqSnapshot", "compileJava");
        assertThat(build.exists("build/generated-sources/jooq/com/example/jooq/routines/Discount.java")).isTrue();
        assertThat(build.exists("build/generated-sources/jooq/com/example/jooq/routines/CloseOrder.java")).isTrue();

        // The same snapshot with <routines>false</routines>, so without the classes.
        build.copy("codegen.xml", "src/main/jooq/codegen.xml");
        build.build("verifyJooqSnapshot", "compileJava");
        assertThat(build.exists("build/generated-sources/jooq/com/example/jooq/routines")).isFalse();
    }

    @Test
    void theRoutineModeNoneKeepsRoutinesOutOfTheSnapshotAndTheGeneratedCode()
    {
        ConsumerBuild build = routineConsumer();
        build.write("build.gradle.kts", build.read("build.gradle.kts").replace("dump {", "dump {\n                        routines = \"none\""));

        build.build("exportJooqSnapshot");
        assertThat(build.read("src/main/jooq/schema.sql")).doesNotContain("CREATE FUNCTION", "CREATE PROCEDURE").contains("CREATE TABLE `app`.`discount`");
        build.build("verifyJooqSnapshot", "compileJava");

        assertThat(build.exists("build/generated-sources/jooq/com/example/jooq/routines")).isFalse();
        // A table that shares its name with a routine stays.
        assertThat(build.exists("build/generated-sources/jooq/com/example/jooq/tables/Discount.java")).isTrue();
    }

    @Test
    void theRoutineModeFullVerifiesToo()
    {
        ConsumerBuild build = routineConsumer();
        build.write("build.gradle.kts", build.read("build.gradle.kts").replace("dump {", "dump {\n                        routines = \"full\""));

        build.build("exportJooqSnapshot");
        assertThat(build.read("src/main/jooq/schema.sql")).contains("DELIMITER ;;\n", "rate * 2", "'closing;'").doesNotContain("DEFINER=");
        build.build("verifyJooqSnapshot");
    }

    @Test
    void aReaderModelDriftFailsTheVerification()
    {
        ConsumerBuild build = driftConsumer("mysql-model-drift");

        BuildResult result = build.buildAndFail("verifyJooqSnapshot");

        assertThat(result.getOutput()).contains(
            "The reader rules have drifted. The mysql-model-drift snapshot reader reads the dumped schema differently from how jOOQ reads the live database.",
            "  model: app.orders",
            "This is not fixed by exporting the snapshot again.",
            "Written in build/jooq-schema-snapshot/reader-check/: model/reader, model/live");
        assertThat(result.getOutput()).doesNotContain("generated Java:", "does not match the schema the migrations produce");
        assertThat(build.read("build/jooq-schema-snapshot/reader-check/model/live/app.orders.xml")).contains("one row per order");
        assertThat(build.read("build/jooq-schema-snapshot/reader-check/model/reader/app.orders.xml")).doesNotContain("one row per order");
    }

    @Test
    void aReaderJavaDriftFailsTheVerification()
    {
        ConsumerBuild build = driftConsumer("mysql-java-drift");

        BuildResult result = build.buildAndFail("verifyJooqSnapshot");

        assertThat(result.getOutput()).contains(
            "The reader rules have drifted. The mysql-java-drift snapshot reader reads the dumped schema differently from how jOOQ reads the live database.",
            "  generated Java: ",
            "com/example/jooq/enums/OrdersStatus.java",
            "Written in build/jooq-schema-snapshot/reader-check/: java/reader, java/live");
        assertThat(result.getOutput()).doesNotContain("  model: ", "does not match the schema the migrations produce");
    }

    @Test
    void aDialectThatComparesExportedModelsVerifiesWhateverItsReadersModelHolds()
    {
        ConsumerBuild build = driftConsumer("mysql-exported-model");

        BuildResult result = build.build("verifyJooqSnapshot");

        assertThat(result.getOutput()).contains("the committed snapshot matches the schema the migrations produce, and the reader reads it as jOOQ reads the database");
    }

    @Test
    void aDifferenceBetweenTheExportedModelsFailsTheVerification()
    {
        ConsumerBuild build = driftConsumer("mysql-exported-model-drift");

        BuildResult result = build.buildAndFail("verifyJooqSnapshot");

        assertThat(result.getOutput()).contains(
            "The reader rules have drifted. The mysql-exported-model-drift snapshot reader reads the dumped schema differently from how jOOQ reads the live database.",
            "  model: app.orders\n");
        assertThat(build.read("build/jooq-schema-snapshot/reader-check/model/live/app.orders.xml")).contains("one row per order");
        assertThat(build.read("build/jooq-schema-snapshot/reader-check/model/reader/app.orders.xml")).doesNotContain("one row per order");
    }

    @Test
    void viewsThatTheSnapshotHoldsWithoutTheirSqlAreComparedWithoutItUnlessTheModeIsFull()
    {
        ConsumerBuild build = driftConsumer("mysql-view-signatures");

        BuildResult signatures = build.build("verifyJooqSnapshot");
        assertThat(signatures.getOutput()).contains("the committed snapshot matches the schema the migrations produce, and the reader reads it as jOOQ reads the database");

        build.write("build.gradle.kts", build.read("build.gradle.kts").replace("dump {", "dump {\n                        views = \"full\""));
        BuildResult full = build.buildAndFail("verifyJooqSnapshot");
        assertThat(full.getOutput()).contains("The reader rules have drifted.", "  model: app.customer_totals, app.paid_orders\n",
            "  generated Java: com/example/jooq/tables/CustomerTotals.java, com/example/jooq/tables/PaidOrders.java\n");
    }

    @Test
    void viewsVerifyInEveryModeAndASnapshotOfAnotherModeIsStale()
    {
        ConsumerBuild build = flywayConsumer("mysql", "");
        String script = build.read("build.gradle.kts");

        build.write("build.gradle.kts", script.replace("dump {", "dump {\n                        views = \"none\""));
        BuildResult none = build.buildAndFail("verifyJooqSnapshot");
        assertThat(none.getOutput()).contains("  not produced any more: app.customer_totals, app.paid_orders\n").doesNotContain("The reader rules have drifted");
        build.build("exportJooqSnapshot");
        assertThat(build.read("src/main/jooq/schema.sql")).doesNotContain("VIEW");
        build.build("verifyJooqSnapshot", "compileJava");
        assertThat(build.exists("build/generated-sources/jooq/com/example/jooq/tables/PaidOrders.java")).isFalse();

        // The header mode never gives the view mode full. The reader types the plain projection; the other view needs a header.
        build.write("build.gradle.kts", script.replace("excludes = listOf(", "viewColumnHeader = \"never\"\n                        excludes = listOf(\"app\\\\.customer_totals\", "));
        build.build("exportJooqSnapshot");
        assertThat(build.read("src/main/jooq/schema.sql")).contains("VIEW `app`.`paid_orders` AS select `app`.`orders`.`id` AS `id`").doesNotContain("-- @column");
        build.build("verifyJooqSnapshot");

        build.write("build.gradle.kts", script.replace("dump {", "dump {\n                        views = \"full\""));
        build.build("exportJooqSnapshot");
        assertThat(build.read("src/main/jooq/schema.sql")).isEqualTo(build.copy("schema-0.1.0.sql", "expected.sql").read("expected.sql"));
        build.build("verifyJooqSnapshot");
    }

    @Test
    void generatedCodeWithoutViewsVerifiesAndTheSnapshotStillHoldsTheViews()
    {
        ConsumerBuild build = routineConsumer();
        build.write("build.gradle.kts", build.read("build.gradle.kts").replace("dialect = \"mysql\"", "dialect = \"mysql\"\n                    generateViews = false"));
        // A routine with the name of a view, which jOOQ's exclude patterns do not tell apart.
        build.write("src/main/resources/db/migration/V3__paid_orders.sql", "CREATE FUNCTION paid_orders() RETURNS int NO SQL RETURN 1;\n");

        build.build("exportJooqSnapshot");
        assertThat(build.read("src/main/jooq/schema.sql")).contains("VIEW `app`.`paid_orders`", "FUNCTION `app`.`paid_orders`");
        build.build("verifyJooqSnapshot", "compileJava");
        assertThat(build.exists("build/generated-sources/jooq/com/example/jooq/tables/PaidOrders.java")).isFalse();
        assertThat(build.exists("build/generated-sources/jooq/com/example/jooq/routines/PaidOrders.java")).isTrue();
    }

    @Test
    void aViewWithoutColumnTypesVerifiesWhenItsClassIsNotWanted()
    {
        assertThatAViewWithoutColumnTypesVerifiesWhenItsClassIsNotWanted(flywayConsumer("mysql", ""));
    }

    @Test
    void aViewWithoutColumnTypesVerifiesWhenItsClassIsNotWantedAndTheDialectComparesExportedModels()
    {
        assertThatAViewWithoutColumnTypesVerifiesWhenItsClassIsNotWanted(driftConsumer("mysql-exported-model"));
    }

    private static void assertThatAViewWithoutColumnTypesVerifiesWhenItsClassIsNotWanted(ConsumerBuild build)
    {
        build.write("build.gradle.kts", build.read("build.gradle.kts").replace("dump {", "dump {\n                        viewColumnHeader = \"never\""));
        String script = build.read("build.gradle.kts");
        build.build("exportJooqSnapshot");

        BuildResult wanted = build.buildAndFail("verifyJooqSnapshot");
        assertThat(wanted.getOutput()).contains("jOOQ would generate classes of views whose column types the schema snapshot does not tell:\n", "  app.customer_totals (schema.sql:")
            .doesNotContain("The reader rules have drifted");

        build.write("build.gradle.kts", script.replace("schemas = listOf", "generateViews = false\n                    schemas = listOf"));
        build.build("verifyJooqSnapshot", "generateJooqFromSnapshot");

        build.write("build.gradle.kts", script);
        build.write("src/main/jooq/codegen.xml", build.read("src/main/jooq/codegen.xml").replace("<includes>.*</includes>", "<includes>.*</includes><excludes>customer_totals</excludes>"));
        build.build("verifyJooqSnapshot", "generateJooqFromSnapshot");
        assertThat(build.exists("build/generated-sources/jooq/com/example/jooq/tables/PaidOrders.java")).isTrue();
    }

    @Test
    void theSnapshotOfRelease010IsStaleAndTheMessageNamesItsViews()
    {
        ConsumerBuild build = flywayConsumer("mysql", "").copy("schema-0.1.0.sql", "src/main/jooq/schema.sql");

        BuildResult result = build.buildAndFail("verifyJooqSnapshot");

        assertThat(result.getOutput()).contains(
            "The committed jOOQ schema snapshot does not match the schema the migrations produce.",
            "  changed: app.customer_totals, app.paid_orders\n",
            "Run:  ./gradlew :exportJooqSnapshot\n").doesNotContain("The reader rules have drifted");
        build.build("exportJooqSnapshot", "verifyJooqSnapshot");
    }

    @Test
    void aChangedColumnOfAViewWithoutItsSqlFailsTheVerification()
    {
        BuildResult result = driftConsumer("mysql-view-signatures-drift").buildAndFail("verifyJooqSnapshot");

        assertThat(result.getOutput()).contains("The reader rules have drifted.", "  model: app.customer_totals\n",
            "  generated Java: com/example/jooq/tables/CustomerTotals.java");
        assertThat(result.getOutput()).doesNotContain("PaidOrders.java, ", "app.paid_orders\n");
    }

    @Test
    void viewsThatTheSnapshotHoldsWithTheirSqlAreComparedWithIt()
    {
        // The view mode is the default, signatures, which this dialect's dumper does not follow.
        BuildResult result = driftConsumer("mysql-view-full-drift").buildAndFail("verifyJooqSnapshot");

        assertThat(result.getOutput()).contains("The reader rules have drifted.", "  model: app.customer_totals, app.paid_orders\n",
            "  generated Java: com/example/jooq/tables/CustomerTotals.java, com/example/jooq/tables/PaidOrders.java\n");
    }

    /** A consumer whose migrations create a function and a procedure, and whose generator configuration leaves them to jOOQ's default. */
    private ConsumerBuild routineConsumer()
    {
        ConsumerBuild build = flywayConsumer("mysql", "");
        // MySQL lets a user without SUPER create a function while binary logging is on only with this flag.
        build.write("build.gradle.kts", build.read("build.gradle.kts").replace("databaseName = \"app\"", "databaseName = \"app\"\n            command = listOf(\"--log-bin-trust-function-creators=1\")"));
        build.write("src/main/jooq/codegen.xml", build.read("src/main/jooq/codegen.xml").replace("<routines>false</routines>", ""));
        return build.write("src/main/resources/db/migration/V2__routines.sql", """
            CREATE TABLE discount (
              rate decimal(5,2) NOT NULL
            );

            CREATE FUNCTION discount(rate decimal(5,2)) RETURNS decimal(12,4) DETERMINISTIC RETURN rate * 2;

            DELIMITER //
            CREATE PROCEDURE close_order(IN order_id bigint unsigned, OUT note varchar(20))
            BEGIN
              SET note = 'closing;';
            END//
            DELIMITER ;
            """);
    }

    /** A dialect from the consumer's own tooling: no default coordinates, so the build adds the dialect, the driver, Testcontainers and Flyway. */
    private ConsumerBuild driftConsumer(String dialect)
    {
        ConsumerBuild build = flywayConsumer(dialect, "");
        build.settings("include(\"drift-dialect\")").copyDriftDialect();
        return build.write("build.gradle.kts", build.read("build.gradle.kts") + """

            dependencies {
                jooqSchemaSnapshotTooling(project(":drift-dialect"))
                jooqSchemaSnapshotTooling("com.mysql:mysql-connector-j:9.7.0")
                jooqSchemaSnapshotTooling("org.testcontainers:testcontainers-mysql:2.0.5")
                jooqSchemaSnapshotTooling("org.flywaydb:flyway-mysql:13.14.0")
            }
            """);
    }

    private ConsumerBuild flywayConsumer(String dialect, String moreMigrations)
    {
        return new ConsumerBuild(dir)
            .settings("")
            .buildScript(ConsumerBuild.JOOQ_VERSION, """
                jooqSchemaSnapshot {
                    dialect = "%s"
                    schemas = listOf("app")
                    codegenConfiguration = layout.projectDirectory.file("src/main/jooq/codegen.xml")
                    database {
                        testcontainers {
                            image = "%s"
                            databaseName = "app"
                        }
                    }
                    migrations {
                        flyway { }
                        %s
                    }
                    dump {
                        excludes = listOf("app\\\\.flyway_schema_history")
                    }
                }
                """.formatted(dialect, ConsumerBuild.MYSQL_IMAGE, moreMigrations))
            .copy("db/migration/V1__orders.sql", "src/main/resources/db/migration/V1__orders.sql")
            .copy("codegen.xml", "src/main/jooq/codegen.xml")
            .copy("schema.sql", "src/main/jooq/schema.sql");
    }

    private static void deleteRecursively(Path directory) throws IOException
    {
        try (var files = Files.walk(directory)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }

    /** The export equals the fixture snapshot the generation tests use; on a difference the export is kept next to the build for a look. */
    static void assertSnapshotIsTheFixture(ConsumerBuild build) throws IOException
    {
        String exported = build.read("src/main/jooq/schema.sql");
        String fixture;
        try (var in = TestcontainersSourceTest.class.getResourceAsStream("/consumer/schema.sql")) {
            fixture = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (!exported.equals(fixture)) {
            Files.writeString(Path.of(System.getProperty("testkit.dir")).resolveSibling("exported-schema.sql"), exported, StandardCharsets.UTF_8);
        }
        assertThat(exported).isEqualTo(fixture);
    }

}
