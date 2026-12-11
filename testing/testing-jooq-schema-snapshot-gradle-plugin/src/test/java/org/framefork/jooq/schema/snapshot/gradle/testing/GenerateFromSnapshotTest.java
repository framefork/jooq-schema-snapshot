package org.framefork.jooq.schema.snapshot.gradle.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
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
