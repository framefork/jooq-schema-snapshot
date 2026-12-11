package org.framefork.jooq.schema.snapshot.gradle.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The Gradle daemon frees the classes that a worker loads when the worker's task ends, so a build of many modules does not run out of metaspace. */
class WorkerMemoryTest
{

    /** The JVM otherwise keeps what only soft references hold until memory is short, and libraries leave such references on Gradle's threads. */
    private static final String GRADLE_PROPERTIES = ConsumerBuild.GRADLE_PROPERTIES.strip() + " -XX:SoftRefLRUPolicyMSPerMB=0\n";

    private static final String NO_LEFTOVERS = "LEFTOVERS jOOQ in 0 class loaders, threads []";

    /**
     * Counts what workers left in the daemon. The JVM's class histogram collects garbage first, and has a line for each class loader that loaded jOOQ,
     * because an enum's constants live as long as its class. The build has no jOOQ outside the workers.
     */
    private static final String COUNT_LEFTOVERS = """

        tasks.register("countLeftovers") {
            dependsOn(%s)
            doLast {
                // By name, because java is the Java plugin's extension in a build script.
                val server = Class.forName("java.lang.management.ManagementFactory").getMethod("getPlatformMBeanServer").invoke(null) as javax.management.MBeanServer
                fun leftovers(): String {
                    // Each collection keeps the soft references used since the one before it.
                    repeat(2) { System.gc() }
                    val histogram = server.invoke(javax.management.ObjectName("com.sun.management:type=DiagnosticCommand"), "gcClassHistogram", arrayOf<Any>(emptyArray<String>()), arrayOf("[Ljava.lang.String;")).toString()
                    val classes = histogram.lines().mapNotNull { it.trim().split(Regex("\\\\s+")).getOrNull(3) }
                    check("java.lang.String" in classes) { "Not a class histogram: " + histogram.take(1000) }
                    val threads = Thread.getAllStackTraces().keys.map { it.name }.filter { it.startsWith("mysql-cj") || it.startsWith("testcontainers") }
                    return "LEFTOVERS jOOQ in " + classes.count { it == "org.jooq.SQLDialect" } + " class loaders, threads " + threads
                }
                // A thread that was told to end may need a moment.
                var found = leftovers()
                repeat(20) {
                    if (found != "%s") {
                        Thread.sleep(500)
                        found = leftovers()
                    }
                }
                println(found)
            }
        }
        """;

    @TempDir
    Path dir;

    @Test
    void generatingInManyProjectsLeavesNoClassesInTheDaemon()
    {
        int projects = 4;
        ConsumerBuild build = new ConsumerBuild(dir);
        build.settings(IntStream.range(0, projects).mapToObj(i -> "include(\"p" + i + "\")").collect(Collectors.joining("\n")))
            .write("gradle.properties", GRADLE_PROPERTIES)
            .write("build.gradle.kts", """
                plugins {
                    id("org.framefork.jooq-schema-snapshot") version "%s" apply false
                }
                """.formatted(ConsumerBuild.PLUGIN_VERSION) + COUNT_LEFTOVERS.formatted("subprojects.map { it.path + \":generateJooqFromSnapshot\" }", NO_LEFTOVERS));
        for (int i = 0; i < projects; i++) {
            build.copy("schema.sql", "p" + i + "/src/main/jooq/schema.sql").write("p" + i + "/build.gradle.kts", """
                plugins {
                    `java-library`
                    id("org.framefork.jooq-schema-snapshot")
                }

                group = "com.example"

                repositories {
                %s}

                dependencies {
                    api("org.jooq:jooq:%s")
                }

                jooqSchemaSnapshot {
                    dialect = "mysql"
                }
                """.formatted(ConsumerBuild.repositories(), ConsumerBuild.JOOQ_VERSION));
        }

        BuildResult result = build.build("countLeftovers", "--rerun-tasks");

        assertThat(result.getOutput()).contains(NO_LEFTOVERS);
    }

    @Test
    void exportingAndVerifyingWithTestcontainersLeavesNoClassesAndNoThreadsInTheDaemon()
    {
        ConsumerBuild build = new ConsumerBuild(dir)
            .settings("")
            .write("gradle.properties", GRADLE_PROPERTIES)
            .buildScript(ConsumerBuild.JOOQ_VERSION, """
                jooqSchemaSnapshot {
                    dialect = "mysql"
                    database {
                        testcontainers {
                            image = "%s"
                            databaseName = "app"
                        }
                    }
                    migrations {
                        flyway { }
                    }
                    dump {
                        excludes = listOf("app\\\\.flyway_schema_history")
                    }
                }

                tasks.verifyJooqSnapshot {
                    mustRunAfter(tasks.exportJooqSnapshot)
                }
                """.formatted(ConsumerBuild.MYSQL_IMAGE) + COUNT_LEFTOVERS.formatted("\"exportJooqSnapshot\", \"verifyJooqSnapshot\"", NO_LEFTOVERS))
            .copy("db/migration/V1__orders.sql", "src/main/resources/db/migration/V1__orders.sql");

        BuildResult result = build.build("countLeftovers");

        assertThat(result.getOutput()).contains("the committed snapshot matches the schema the migrations produce", NO_LEFTOVERS);
    }

}
