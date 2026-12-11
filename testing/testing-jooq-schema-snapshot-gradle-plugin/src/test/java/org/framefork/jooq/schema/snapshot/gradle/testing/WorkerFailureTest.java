package org.framefork.jooq.schema.snapshot.gradle.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Path;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Failures of the workers with an exception whose class only the worker's class loader has. Gradle closes that class loader when the worker ends, and
 * when it then fails to serialize the exception, it prints BUILD FAILED and exits with 0. No Docker needed.
 */
class WorkerFailureTest
{

    private static final String LINK_FAILURE = "Communications link failure";

    @TempDir
    Path dir;

    /** The exit code is the Gradle client's, which TestKit does not run, so the build runs in a process of its own. */
    @ParameterizedTest
    @ValueSource(strings = {"exportJooqSnapshot", "verifyJooqSnapshot", "check"})
    void theProcessExitsWithOneWhenTheDatabaseCannotBeReached(String task) throws Exception
    {
        try (Socket reserved = reservedPort()) {
            ConsumerBuild.ProcessResult result = jdbcConsumer(reserved).buildInProcessOfItsOwn(task);

            assertThat(result.exitCode()).as(result.output()).isEqualTo(1);
            assertThat(result.output()).contains("BUILD FAILED", LINK_FAILURE).doesNotContain("NoClassDefFoundError", "com/mysql/cj/protocol/ServerSession");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"exportJooqSnapshot", "verifyJooqSnapshot"})
    void anUnreachableDatabaseFailsTheBuildWithTheMessagesAndTheStackTraceOfTheDriver(String task) throws Exception
    {
        try (Socket reserved = reservedPort()) {
            BuildResult result = jdbcConsumer(reserved).buildAndFail(task);

            assertThat(result.task(":" + task).getOutcome()).isEqualTo(TaskOutcome.FAILED);
            assertThat(result.getOutput())
                .contains("   > " + LINK_FAILURE, "com.mysql.cj.jdbc.exceptions.CommunicationsException: " + LINK_FAILURE, "java.net.ConnectException: Connection refused",
                    "at com.mysql.cj.protocol.StandardSocketFactory.connect(")
                .doesNotContain("NoClassDefFoundError", "secret-of-the-test");
        }
    }

    @ParameterizedTest
    @CsvSource({
        "exportJooqSnapshot, jdbcDriverClass, FailingDialect.jdbcDriverClass(",
        "verifyJooqSnapshot, reader, FailingDialect.reader(",
        "generateJooqFromSnapshot, reader, FailingDialect.reader(",
        "resolveSpringFlywayLocations, LoaderOptions, LoaderOptions.<init>(",
    })
    void anExceptionOfTheWorkersClassLoaderFailsTheBuild(String task, String message, String frame)
    {
        ConsumerBuild build = failingConsumer();
        if (task.equals("resolveSpringFlywayLocations")) {
            build.write("build.gradle.kts", build.read("build.gradle.kts") + "\njooqSchemaSnapshot.migrations.flyway.locationsFromSpringConfig = file(\"src/main/resources/application.yml\")\n");
        }

        BuildResult result = build.buildAndFail(task);

        assertThat(result.task(":" + task).getOutcome()).isEqualTo(TaskOutcome.FAILED);
        assertThat(result.getOutput())
            .contains("   > " + message + " failed", "com.example.failing.WorkerOnlyException: the cause of it", "com.example.failing.WorkerOnlyException: what was suppressed", frame)
            .doesNotContain("NoClassDefFoundError");
    }

    @Test
    void aFailureOfTheWorkersOwnIsPrintedWithItsPlainMessage()
    {
        ConsumerBuild build = failingConsumer();
        build.write("build.gradle.kts", build.read("build.gradle.kts").replace("url = \"jdbc:failing:app\"", ""));

        BuildResult result = build.buildAndFail("exportJooqSnapshot");

        assertThat(result.getOutput()).contains("   > jooqSchemaSnapshot { database { jdbc { url } } } is required for the JDBC source\n",
            "Caused by: org.gradle.api.GradleException: jooqSchemaSnapshot { database { jdbc { url } } } is required for the JDBC source\n");
    }

    /** A port that refuses connections, and that nothing else can listen on as long as the socket is open: bound, but not listening. */
    private static Socket reservedPort() throws IOException
    {
        Socket socket = new Socket();
        socket.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0));
        return socket;
    }

    private ConsumerBuild jdbcConsumer(Socket reserved)
    {
        return new ConsumerBuild(dir).settings("").buildScript(ConsumerBuild.JOOQ_VERSION, """
            jooqSchemaSnapshot {
                dialect = "mysql"
                database {
                    jdbc {
                        url = "jdbc:mysql://127.0.0.1:%d/app?connectTimeout=5000"
                        username = "reader"
                        password = "secret-of-the-test"
                    }
                }
            }
            """.formatted(reserved.getLocalPort()))
            .copy("schema.sql", "src/main/jooq/schema.sql");
    }

    private ConsumerBuild failingConsumer()
    {
        ConsumerBuild build = new ConsumerBuild(dir).settings("include(\"failing-dialect\")").buildScript(ConsumerBuild.JOOQ_VERSION, """
            jooqSchemaSnapshot {
                dialect = "failing"
                database {
                    jdbc {
                        url = "jdbc:failing:app"
                    }
                }
            }

            val failingDialect = configurations.resolvable("failingDialect") {
                extendsFrom(configurations.jooqSchemaSnapshotTooling.get())
                isTransitive = false
            }

            dependencies {
                jooqSchemaSnapshotTooling(project(":failing-dialect"))
            }

            tasks.resolveSpringFlywayLocations {
                // Its LoaderOptions, before SnakeYAML's.
                toolingClasspath.setFrom(failingDialect, configurations.jooqSchemaSnapshotDatabaseClasspath)
            }
            """);
        for (String file : new String[] {
            "src/main/java/com/example/failing/FailingDialect.java",
            "src/main/java/com/example/failing/WorkerOnlyException.java",
            "src/main/java/org/yaml/snakeyaml/LoaderOptions.java",
            "src/main/resources/META-INF/services/org.framefork.jooq.schema.snapshot.SnapshotDialect"}) {
            build.copy("failing-dialect/" + file, "failing-dialect/" + file);
        }
        return build
            .write("failing-dialect/build.gradle.kts", """
                plugins {
                    `java-library`
                }

                repositories {
                %s}

                dependencies {
                    implementation("org.framefork:jooq-schema-snapshot:%s")
                }
                """.formatted(ConsumerBuild.repositories(), ConsumerBuild.PLUGIN_VERSION))
            .write("src/main/resources/application.yml", "spring.flyway.locations: classpath:db/migration\n")
            .copy("schema.sql", "src/main/jooq/schema.sql");
    }

}
