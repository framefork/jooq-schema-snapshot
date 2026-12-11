package org.framefork.jooq.schema.snapshot.gradle.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code generateJooqFromSnapshot} from the committed fixture snapshot: no database, no Docker. */
class GenerateFromSnapshotTest
{

    private static final String GENERATED = "build/generated-sources/jooq/com/example/jooq/";

    private static final String EXTENSION = """
        jooqSchemaSnapshot {
            dialect = "mysql"
            codegenConfiguration = layout.projectDirectory.file("src/main/jooq/codegen.xml")
        }
        """;

    @TempDir
    Path dir;

    @Test
    void generatesFromTheSnapshotAndTheGeneratedCodeCompiles()
    {
        ConsumerBuild build = consumer(dir, ConsumerBuild.JOOQ_VERSION);
        build.write("src/main/java/com/example/UsesTheTables.java", """
            package com.example;

            import com.example.jooq.enums.OrdersStatus;
            import com.example.jooq.tables.Orders;

            public class UsesTheTables {
                public static Object paidExpress() {
                    return Orders.ORDERS.STATUS.eq(OrdersStatus.PAID).and(Orders.ORDERS.EXPRESS.isTrue());
                }
            }
            """);

        BuildResult result = build.build("compileJava", "--info");

        assertThat(result.task(":generateJooqFromSnapshot").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(result.task(":compileJava").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(build.exists(GENERATED + "tables/Orders.java")).isTrue();
        assertThat(build.exists(GENERATED + "tables/CustomerTotals.java")).as("the view typed by its header").isTrue();
        assertThat(build.read(GENERATED + "tables/Orders.java"))
            .contains("jOOQ version:" + ConsumerBuild.JOOQ_VERSION)
            .contains("Boolean> EXPRESS");
        assertThat(result.getOutput()).contains("[jooq-schema-snapshot] jOOQ " + ConsumerBuild.JOOQ_VERSION + " from ");
    }

    @Test
    void theClassOfAViewHoldsItsSqlOnlyWhenTheSnapshotDoes()
    {
        ConsumerBuild build = consumer(dir, ConsumerBuild.JOOQ_VERSION);
        build.build("compileJava");
        assertThat(build.read(GENERATED + "tables/CustomerTotals.java")).contains("TableField<CustomerTotalsRecord, Long> ORDERS").doesNotContain("create view", "DUAL");

        build.copy("schema-0.1.0.sql", "src/main/jooq/schema.sql").build("compileJava");
        assertThat(build.read(GENERATED + "tables/CustomerTotals.java")).contains("TableField<CustomerTotalsRecord, Long> ORDERS", "create view `customer_totals` as select `c`.`id`");
    }

    @Test
    void runsTheConsumersJooqVersionNotThePluginsCompileVersion()
    {
        // The plugin and the dialect compile against the catalog's jOOQ; the consumer is on an older patch release.
        String older = "3.21.9";
        ConsumerBuild build = consumer(dir, older);
        build.write("build.gradle.kts", build.read("build.gradle.kts") + """

            tasks.register("printGenerateClasspath") {
                val files = configurations.named("jooqSchemaSnapshotGenerateClasspath").map { classpath -> classpath.files.map { it.name }.sorted() }
                doLast { println("GENERATE CLASSPATH " + files.get()) }
            }
            """);

        BuildResult result = build.build("generateJooqFromSnapshot", "printGenerateClasspath", "--info");

        assertThat(result.task(":generateJooqFromSnapshot").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(build.read(GENERATED + "tables/Orders.java")).contains("jOOQ version:" + older);
        assertThat(result.getOutput()).containsPattern("\\[jooq-schema-snapshot] jOOQ " + older.replace(".", "\\.") + " from \\S*jooq-" + older.replace(".", "\\.") + "\\.jar");
        String classpath = result.getOutput().lines().filter(line -> line.startsWith("GENERATE CLASSPATH ")).findFirst().orElseThrow();
        assertThat(classpath)
            .contains("jooq-" + older + ".jar", "jooq-meta-" + older + ".jar", "jooq-codegen-" + older + ".jar", "jooq-schema-snapshot-mysql-")
            .doesNotContain("-" + ConsumerBuild.JOOQ_VERSION + ".jar", "testcontainers", "flyway", "mysql-connector");
    }

    @Test
    void anotherJooqOnTheBuildScriptClasspathDoesNotReplaceTheConsumersJooq()
    {
        // Gradle puts the build script's classpath behind the worker classpath in the worker's class loader; the worker classpath comes first.
        String older = "3.21.9";
        ConsumerBuild build = consumer(dir, older);
        build.write("build.gradle.kts", """
            buildscript {
                repositories {
                    mavenCentral()
                }
                dependencies {
                    classpath("org.jooq:jooq-codegen:%s")
                }
            }

            """.formatted(ConsumerBuild.JOOQ_VERSION) + build.read("build.gradle.kts"));

        BuildResult result = build.build("generateJooqFromSnapshot", "--info");

        assertThat(result.task(":generateJooqFromSnapshot").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(build.read(GENERATED + "tables/Orders.java")).contains("jOOQ version:" + older);
        assertThat(result.getOutput()).containsPattern("\\[jooq-schema-snapshot] jOOQ " + older.replace(".", "\\.") + " from \\S*jooq-" + older.replace(".", "\\.") + "\\.jar");
    }

    @Test
    void theConfigurationCacheIsStoredAndReused()
    {
        ConsumerBuild build = consumer(dir, ConsumerBuild.JOOQ_VERSION);

        BuildResult first = build.build("generateJooqFromSnapshot", "--configuration-cache", "--configuration-cache-problems=fail");
        BuildResult second = build.build("generateJooqFromSnapshot", "--configuration-cache", "--configuration-cache-problems=fail");

        assertThat(first.getOutput()).contains("Configuration cache entry stored.");
        assertThat(first.task(":generateJooqFromSnapshot").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(second.getOutput()).contains("Reusing configuration cache.");
        assertThat(second.task(":generateJooqFromSnapshot").getOutcome()).isEqualTo(TaskOutcome.UP_TO_DATE);
    }

    @Test
    void theConfigurationCacheFlagsFailTheBuildOnAProblem()
    {
        // The control for the test above: with these flags, a configuration cache problem fails the build, not only a crash.
        ConsumerBuild build = consumer(dir, ConsumerBuild.JOOQ_VERSION);
        build.write("build.gradle.kts", build.read("build.gradle.kts") + """

            tasks.register("readsTheProjectAtExecution") {
                doLast { println(project.name) }
            }
            """);

        BuildResult result = build.buildAndFail("readsTheProjectAtExecution", "--configuration-cache", "--configuration-cache-problems=fail");

        assertThat(result.getOutput()).contains("1 problem was found storing the configuration cache.", "Configuration cache entry discarded with 1 problem.");
    }

    @Test
    void theGenerationIsTakenFromTheBuildCacheInAnotherDirectory(@TempDir Path cache)
    {
        String settings = """
            buildCache {
                local {
                    directory = file("%s")
                }
            }
            """.formatted(cache.toString().replace('\\', '/'));
        ConsumerBuild first = consumer(dir.resolve("first"), ConsumerBuild.JOOQ_VERSION).settings(settings);
        ConsumerBuild second = consumer(dir.resolve("second"), ConsumerBuild.JOOQ_VERSION).settings(settings);

        BuildResult stored = first.build("generateJooqFromSnapshot", "--build-cache");
        BuildResult relocated = second.build("generateJooqFromSnapshot", "--build-cache");

        assertThat(stored.task(":generateJooqFromSnapshot").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(relocated.task(":generateJooqFromSnapshot").getOutcome()).isEqualTo(TaskOutcome.FROM_CACHE);
        assertThat(second.read(GENERATED + "tables/Orders.java")).isEqualTo(first.read(GENERATED + "tables/Orders.java"));
    }

    @Test
    void jooqsOwnCodegenPluginGeneratesWithTheSnapshotDatabase()
    {
        ConsumerBuild build = jooqPluginConsumer(dir);

        BuildResult result = build.build("compileJava");

        assertThat(result.task(":jooqCodegen").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(result.task(":compileJava").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(build.exists("build/generated-sources/jooq/com/example/app/jooq/enums/OrdersStatus.java")).isTrue();
        assertThat(build.exists("build/generated-sources/jooq/com/example/app/jooq/tables/CustomerTotals.java")).isTrue();
    }

    @Test
    void aViewWithoutColumnTypesFailsTheGenerationOnlyWhenItsClassIsWanted()
    {
        ConsumerBuild build = consumer(dir, ConsumerBuild.JOOQ_VERSION).write("src/main/jooq/schema.sql", withUntypedViews());

        BuildResult wanted = build.buildAndFail("generateJooqFromSnapshot");
        assertThat(wanted.getOutput()).contains("  app.busy (schema.sql:20): it is not a plain projection of one table\n", "  app.busy_too (schema.sql:22): its source app.busy is a view\n",
            "jooqSchemaSnapshot { generateViews = false }");

        String codegen = build.read("src/main/jooq/codegen.xml");
        build.write("src/main/jooq/codegen.xml", codegen.replace("<includes>.*</includes>", "<includes>.*</includes><excludes>app\\.busy.*</excludes>"));
        assertThat(build.build("compileJava").task(":compileJava").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(build.exists(GENERATED + "tables/PaidOrders.java")).isTrue();

        build.write("src/main/jooq/codegen.xml", codegen);
        build.write("build.gradle.kts", build.read("build.gradle.kts").replace("dialect = \"mysql\"", "dialect = \"mysql\"\n    generateViews = false"));
        assertThat(build.build("compileJava").task(":generateJooqFromSnapshot").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(build.exists(GENERATED + "tables/Orders.java")).isTrue();
        assertThat(build.exists(GENERATED + "tables/PaidOrders.java")).isFalse();
    }

    @Test
    void jooqsOwnCodegenPluginFailsOnAViewWithoutColumnTypesOnlyWhenItsClassIsWanted()
    {
        ConsumerBuild build = jooqPluginConsumer(dir).write("src/main/jooq/schema.sql", withUntypedViews());
        String script = build.read("build.gradle.kts");

        BuildResult wanted = build.buildAndFail("jooqCodegen");
        assertThat(wanted.getOutput()).contains("  app.busy (schema.sql:20): it is not a plain projection of one table\n", "  app.busy_too (schema.sql:22): its source app.busy is a view\n");

        build.write("build.gradle.kts", script.replace("inputSchema = \"app\"", "inputSchema = \"app\"\n excludes = \"busy.*\""));
        build.build("jooqCodegen");
        assertThat(build.exists("build/generated-sources/jooq/com/example/app/jooq/tables/PaidOrders.java")).isTrue();

        build.write("build.gradle.kts", script.replace("properties {\n", "properties {\n property { key = \"includeViews\"; value = \"false\" }\n"));
        build.build("jooqCodegen");
        assertThat(build.exists("build/generated-sources/jooq/com/example/app/jooq/tables/Orders.java")).isTrue();
        assertThat(build.exists("build/generated-sources/jooq/com/example/app/jooq/tables/PaidOrders.java")).isFalse();
    }

    @Test
    void generatesFromTheOutputOfMysqldump()
    {
        // The file has no USE, and needs no configuration: the header comment names the database.
        ConsumerBuild build = consumer(dir, ConsumerBuild.JOOQ_VERSION).copy("mysqldump.sql", "src/main/jooq/schema.sql");
        String script = build.read("build.gradle.kts");

        assertThat(build.buildAndFail("generateJooqFromSnapshot").getOutput()).contains("  app.customer_totals (schema.sql:").doesNotContain("  app.paid_orders (");

        build.write("build.gradle.kts", script.replace("dialect = \"mysql\"", "dialect = \"mysql\"\n    generateViews = false"));
        BuildResult result = build.build("compileJava");
        assertThat(result.getOutput()).containsOnlyOnce("app.close_order");
        assertThat(build.exists(GENERATED + "tables/Orders.java")).isTrue();
        assertThat(build.exists(GENERATED + "tables/PaidOrders.java")).isFalse();

        build.write("src/main/jooq/schema.sql", build.read("src/main/jooq/schema.sql").replaceAll("(?m)^-- Dump completed.*\n", ""));
        assertThat(build.build("generateJooqFromSnapshot").getOutput()).containsOnlyOnce("schema.sql may be cut off");

        // Without the header, the one schema of the extension is the file's schema.
        build.write("src/main/jooq/schema.sql", build.read("src/main/jooq/schema.sql").replaceAll("(?m)^--.*\n", ""));
        assertThat(build.buildAndFail("generateJooqFromSnapshot").getOutput()).contains("no schema for customers. The file is mysqldump output that does not name its database.");
        build.write("build.gradle.kts", build.read("build.gradle.kts").replace("generateViews = false", "generateViews = false\n    schemas = listOf(\"app\")"));
        build.build("generateJooqFromSnapshot");
    }

    @Test
    void aMysqldumpFileOfADatabaseWithAnotherNameThanInTheCode()
    {
        ConsumerBuild build = consumer(dir, ConsumerBuild.JOOQ_VERSION);
        build.write("src/main/jooq/schema.sql", ConsumerBuild.resource("mysqldump.sql").replace("Database: app", "Database: app_dev"));
        String script = build.read("build.gradle.kts").replace("dialect = \"mysql\"", "dialect = \"mysql\"\n    generateViews = false");
        build.write("build.gradle.kts", script.replace("generateViews = false", "generateViews = false\n    schemas = listOf(\"app\")"));
        assertThat(build.buildAndFail("generateJooqFromSnapshot").getOutput())
            .contains("The schema snapshot holds none of the schemas to generate, [app]. It holds [app_dev]. Schema names are case-sensitive. The file itself names them,", "outputSchema");

        build.write("build.gradle.kts", script);
        build.write("src/main/jooq/codegen.xml", build.read("src/main/jooq/codegen.xml").replace("<database>", "<database><inputSchema>app_dev</inputSchema><outputSchema>app</outputSchema>"));
        build.build("compileJava");
        assertThat(build.read(GENERATED + "App.java")).contains("DSL.name(\"app\")");
        assertThat(build.exists(GENERATED + "enums/OrdersStatus.java")).isTrue();

        // A dump joined by hand from one without a header and one with it.
        build.write("src/main/jooq/codegen.xml", ConsumerBuild.resource("codegen.xml"));
        build.write("build.gradle.kts", script.replace("generateViews = false", "generateViews = false\n    schemas = listOf(\"app\")"));
        build.write("src/main/jooq/schema.sql", "USE app;\nDROP TABLE IF EXISTS `joined`;\nCREATE TABLE `joined` (\n  `id` int NOT NULL\n) ENGINE=InnoDB;\n" + ConsumerBuild.resource("mysqldump.sql"));
        build.build("generateJooqFromSnapshot");
        assertThat(build.exists(GENERATED + "tables/Joined.java")).isTrue();
        assertThat(build.exists(GENERATED + "tables/Orders.java")).isTrue();
    }

    @Test
    void aSnapshotWithNoneOfTheSchemasToGenerateFails()
    {
        ConsumerBuild build = consumer(dir, ConsumerBuild.JOOQ_VERSION);
        build.write("build.gradle.kts", build.read("build.gradle.kts").replace("dialect = \"mysql\"", "dialect = \"mysql\"\n    schemas = listOf(\"App\")"));

        assertThat(build.buildAndFail("generateJooqFromSnapshot").getOutput()).contains("The schema snapshot holds none of the schemas to generate, [App]. It holds [app].");
    }

    @Test
    void jooqsOwnCodegenPluginGeneratesFromTheOutputOfMysqldump()
    {
        // The warning is a warning: it shows when jOOQ logs nothing below that.
        ConsumerBuild build = jooqPluginConsumer(dir).copy("mysqldump.sql", "src/main/jooq/schema.sql");
        build.write("build.gradle.kts", build.read("build.gradle.kts")
            .replace("inputSchema = \"app\"", "inputSchema = \"app\"\n excludes = \"customer_totals\"")
            .replace("configuration {\n", "configuration {\n logging = org.jooq.meta.jaxb.Logging.WARN\n"));

        assertThat(build.build("compileJava").getOutput()).containsOnlyOnce("app.close_order");

        assertThat(build.exists("build/generated-sources/jooq/com/example/app/jooq/tables/Orders.java")).isTrue();
        assertThat(build.exists("build/generated-sources/jooq/com/example/app/jooq/tables/PaidOrders.java")).isTrue();
    }

    @Test
    void theVerificationOfMysqldumpsOutputFailsBeforeADatabaseStarts()
    {
        ConsumerBuild build = consumer(dir, ConsumerBuild.JOOQ_VERSION).copy("mysqldump.sql", "src/main/jooq/schema.sql");

        BuildResult result = build.buildAndFail("verifyJooqSnapshot");

        assertThat(result.getOutput()).contains("src/main/jooq/schema.sql is mysqldump output, which verifyJooqSnapshot cannot compare with the database.",
            "Run ./gradlew :exportJooqSnapshot to replace it with a snapshot, or set jooqSchemaSnapshot { verify { addToCheck = false } }.").doesNotContain("mysql:8.4 started");
    }

    @Test
    void aSnapshotThatIsNotUtf8FailsWithItsNameAndTheWaysOut() throws IOException
    {
        byte[] latin1 = (ConsumerBuild.resource("mysqldump.sql") + "INSERT INTO `customers` VALUES (1,_binary 'ÿþ');\n").getBytes(StandardCharsets.ISO_8859_1);
        ConsumerBuild build = consumer(dir.resolve("plugin"), ConsumerBuild.JOOQ_VERSION);
        Files.write(build.dir.resolve("src/main/jooq/schema.sql"), latin1);
        ConsumerBuild jooqs = jooqPluginConsumer(dir.resolve("jooqs"));
        Files.write(jooqs.dir.resolve("src/main/jooq/schema.sql"), latin1);

        for (BuildResult result : List.of(build.buildAndFail("generateJooqFromSnapshot"), build.buildAndFail("verifyJooqSnapshot"), jooqs.buildAndFail("jooqCodegen"))) {
            assertThat(result.getOutput()).contains("schema.sql is not valid UTF-8. ", "--no-data", "--hex-blob", "--default-character-set=utf8mb4").doesNotContain("mysql:8.4 started");
        }
    }

    /** The fixture snapshot with a view the reader cannot type, and a view over it. */
    private static String withUntypedViews()
    {
        String[] parts = ConsumerBuild.resource("schema.sql").split("\n-- @column", 2);
        return parts[0] + """

            CREATE VIEW `app`.`busy` AS select count(0) AS `n` from `app`.`orders`;

            CREATE VIEW `app`.`busy_too` AS select `app`.`busy`.`n` AS `n` from `app`.`busy`;

            -- @column""" + parts[1];
    }

    /** A consumer of jOOQ's own Gradle plugin. */
    private static ConsumerBuild jooqPluginConsumer(Path dir)
    {
        // The route without this plugin, as the README shows it: jOOQ's Gradle plugin, the dialect artifact, the scripts property. jOOQ's plugin
        // loads its jooqCodegen configuration in a child class loader of its own, where FrameforkInMemoryXMLDatabase cannot reach the package-private
        // field of XMLDatabase in the parent (IllegalAccessError: a split package works only within one class loader). So the dialect artifact goes
        // on the build script's classpath, the class loader of jOOQ's plugin.
        ConsumerBuild build = new ConsumerBuild(dir).settings("");
        build.copy("schema.sql", "src/main/jooq/schema.sql");
        build.write("build.gradle.kts", """
            buildscript {
                repositories {
            %2$s    }
                dependencies {
                    // On the build script's classpath, next to jOOQ's plugin and its jooq-meta: the split package needs one class loader.
                    classpath("org.framefork:jooq-schema-snapshot-mysql:%3$s")
                }
            }

            plugins {
                `java-library`
                id("org.jooq.jooq-codegen-gradle") version "%1$s"
            }

            repositories {
            %2$s}

            dependencies {
                api("org.jooq:jooq:%1$s")
            }

            jooq {
                configuration {
                    generator {
                        database {
                            name = "org.framefork.jooq.schema.snapshot.mysql.MySqlSnapshotDatabase"
                            inputSchema = "app"
                            properties {
                                property {
                                    key = "scripts"
                                    value = "src/main/jooq/schema.sql"
                                }
                            }
                        }
                        target {
                            packageName = "com.example.app.jooq"
                        }
                    }
                }
            }

            sourceSets.main {
                java.srcDir(tasks.named("jooqCodegen"))
            }
            """.formatted(ConsumerBuild.JOOQ_VERSION, ConsumerBuild.repositories(), ConsumerBuild.PLUGIN_VERSION));
        return build;
    }

    private static ConsumerBuild consumer(Path dir, String jooqVersion)
    {
        return new ConsumerBuild(dir)
            .settings("")
            .buildScript(jooqVersion, EXTENSION)
            .copy("schema.sql", "src/main/jooq/schema.sql")
            .copy("codegen.xml", "src/main/jooq/codegen.xml");
    }

}
