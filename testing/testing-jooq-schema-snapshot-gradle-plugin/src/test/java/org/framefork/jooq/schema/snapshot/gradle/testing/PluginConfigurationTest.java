package org.framefork.jooq.schema.snapshot.gradle.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.gradle.testkit.runner.BuildResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** How the plugin wires into the build, checked without running any of its tasks. */
class PluginConfigurationTest
{

    @TempDir
    Path dir;

    @Test
    void checkRunsTheVerificationUnlessTheTestsAreExcluded()
    {
        ConsumerBuild build = consumer("""
            jooqSchemaSnapshot {
                dialect = "mysql"
            }
            """);

        assertThat(build.build("check", "--dry-run").getOutput()).contains(":verifyJooqSnapshot SKIPPED");
        assertThat(build.build("check", "-x", "test", "--dry-run").getOutput()).contains(":check SKIPPED").doesNotContain(":verifyJooqSnapshot");
        assertThat(build.build("check", "-x", ":test", "--dry-run").getOutput()).doesNotContain(":verifyJooqSnapshot");
    }

    @Test
    void checkLeavesTheVerificationOutWhenTold()
    {
        ConsumerBuild build = consumer("""
            jooqSchemaSnapshot {
                dialect = "mysql"
                verify {
                    addToCheck = false
                }
            }
            """);

        assertThat(build.build("check", "--dry-run").getOutput()).contains(":check SKIPPED").doesNotContain(":verifyJooqSnapshot");
    }

    @Test
    void anUnknownDumpModeFailsBeforeTheDatabaseIsOpened()
    {
        ConsumerBuild build = consumer("""
            jooqSchemaSnapshot {
                dialect = "mysql"
                dump {
                    routines = "false"
                    views = "none"
                }
            }
            """);

        BuildResult result = build.buildAndFail("exportJooqSnapshot");

        assertThat(result.getOutput()).contains("Unknown dump mode 'false'; use none, signatures or full").doesNotContain(" started in ");
    }

    @Test
    void viewSignaturesWithoutHeadersFailBeforeTheDatabaseIsOpened()
    {
        ConsumerBuild build = consumer("""
            jooqSchemaSnapshot {
                dialect = "mysql"
                dump {
                    views = "signatures"
                    viewColumnHeader = "never"
                }
            }
            """);

        BuildResult result = build.buildAndFail("exportJooqSnapshot");

        assertThat(result.getOutput()).contains("The view mode signatures needs the view column headers that the header mode never leaves out.").doesNotContain(" started in ");
    }

    @Test
    void theViewModeOfATaskTheBuildRegistersFollowsItsHeaderMode()
    {
        ConsumerBuild build = consumer("""
            fun viewsOf(header: String?): String {
                val task = tasks.create<org.framefork.jooq.schema.snapshot.gradle.ExportJooqSnapshot>("export" + header)
                header?.let { task.viewColumnHeader.set(it) }
                return header + "=" + task.views.get()
            }

            println("VIEWS " + listOf(null, "always", "when-needed", "never").map { viewsOf(it) })
            """);

        assertThat(build.build("help").getOutput()).contains("VIEWS [null=signatures, always=signatures, when-needed=signatures, never=full]");
    }

    @Test
    void bothSourcesFailWhileTheBuildScriptIsEvaluated()
    {
        ConsumerBuild build = consumer("""
            jooqSchemaSnapshot {
                dialect = "mysql"
                database {
                    testcontainers {
                        image = "mysql:8.4.10"
                    }
                    jdbc {
                        url = "jdbc:mysql://localhost:3306/app"
                    }
                }
            }
            """);

        BuildResult result = build.buildAndFail("help");

        assertThat(result.getOutput()).contains(
            "jooqSchemaSnapshot { database { } } configures both testcontainers { } and jdbc { }; keep the one the dump should come from.",
            "build.gradle.kts' line: ");
    }

    @Test
    void theSuggestedExportCommandNamesTheProjectOfTheTask() throws IOException
    {
        // The repository root is the Gradle root: no cd. The test's own .git, so a .git above the temporary directory does not count.
        Files.createDirectories(dir.resolve(".git"));
        ConsumerBuild build = consumerWithSubproject(dir);

        assertThat(build.build("printExportCommand").getOutput()).contains(
            "export command of :printExportCommand: ./gradlew :exportJooqSnapshot",
            "export command of :services:schema:printExportCommand: ./gradlew :services:schema:exportJooqSnapshot");
    }

    @Test
    void theSuggestedExportCommandStartsInTheRepositoryRootWhenGradleRunsBelowIt() throws IOException
    {
        Files.createDirectories(dir.resolve(".git"));
        ConsumerBuild build = consumerWithSubproject(dir.resolve("backend/app"));

        assertThat(build.build("printExportCommand").getOutput()).contains(
            "export command of :printExportCommand: cd backend/app && ./gradlew :exportJooqSnapshot",
            "export command of :services:schema:printExportCommand: cd backend/app && ./gradlew :services:schema:exportJooqSnapshot");
    }

    /** A root project and its subproject {@code :services:schema}, both with the plugin and a task that prints the suggested export command. */
    private static ConsumerBuild consumerWithSubproject(Path projectDir)
    {
        String printExportCommand = """
            jooqSchemaSnapshot {
                dialect = "mysql"
            }

            tasks.register("printExportCommand") {
                val command = jooqSchemaSnapshot.verify.exportCommand
                doLast {
                    println("export command of " + path + ": " + command.get())
                }
            }
            """;
        return new ConsumerBuild(projectDir)
            .settings("include(\"services:schema\")\n")
            .buildScript(ConsumerBuild.JOOQ_VERSION, printExportCommand)
            .write("services/schema/build.gradle.kts", """
                plugins {
                    `java-library`
                    id("org.framefork.jooq-schema-snapshot")
                }

                repositories {
                %s}

                dependencies {
                    api("org.jooq:jooq:%s")
                }

                %s
                """.formatted(ConsumerBuild.repositories(), ConsumerBuild.JOOQ_VERSION, printExportCommand));
    }

    private ConsumerBuild consumer(String body)
    {
        return new ConsumerBuild(dir).settings("").buildScript(ConsumerBuild.JOOQ_VERSION, body);
    }

}
