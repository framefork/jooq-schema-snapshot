package org.framefork.jooq.schema.snapshot.gradle.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Which source sets compile the generated code, and so depend on {@code generateJooqFromSnapshot}. */
class SourceSetTest
{

    private static final String GENERATED = "build/generated-sources/jooq/com/example/jooq/";

    @TempDir
    Path dir;

    @Test
    void aSecondSourceSetHoldsTheGeneratorStrategyOfTheGeneration()
    {
        ConsumerBuild build = strategyConsumer();

        BuildResult result = build.build("compileJava");

        assertThat(result.task(":compileCodegenJava").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(result.task(":generateJooqFromSnapshot").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(result.task(":compileJava").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(build.exists(GENERATED + "tables/OrdersFromStrategy.java")).as("the strategy named the class").isTrue();
    }

    @Test
    void theConfigurationCacheIsStoredAndReusedWithTheStrategyInASecondSourceSet()
    {
        ConsumerBuild build = strategyConsumer();

        BuildResult first = build.build("compileJava", "--configuration-cache", "--configuration-cache-problems=fail");
        BuildResult second = build.build("compileJava", "--configuration-cache", "--configuration-cache-problems=fail");

        assertThat(first.getOutput()).contains("Configuration cache entry stored.");
        assertThat(first.task(":compileJava").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(second.getOutput()).contains("Reusing configuration cache.");
        assertThat(second.task(":compileCodegenJava").getOutcome()).isEqualTo(TaskOutcome.UP_TO_DATE);
        assertThat(second.task(":generateJooqFromSnapshot").getOutcome()).isEqualTo(TaskOutcome.UP_TO_DATE);
        assertThat(second.task(":compileJava").getOutcome()).isEqualTo(TaskOutcome.UP_TO_DATE);
    }

    @Test
    void onlyTheMainSourceSetDependsOnTheGenerationByDefault()
    {
        ConsumerBuild build = strategyConsumer();

        assertThat(build.build("compileJava", "--dry-run").getOutput()).contains(":generateJooqFromSnapshot SKIPPED", ":compileJava SKIPPED");
        assertThat(build.build("compileCodegenJava", "--dry-run").getOutput()).contains(":compileCodegenJava SKIPPED").doesNotContain(":generateJooqFromSnapshot");
    }

    @Test
    void onlyTheNamedSourceSetDependsOnTheGeneration()
    {
        ConsumerBuild build = new ConsumerBuild(dir)
            .settings("")
            // The source set exists before the extension names it, so the plugin has to read the name late.
            .buildScript(ConsumerBuild.JOOQ_VERSION, """
                sourceSets.create("db")

                dependencies {
                    "dbImplementation"("org.jooq:jooq:%s")
                }

                jooqSchemaSnapshot {
                    dialect = "mysql"
                    sourceSet = "db"
                }
                """.formatted(ConsumerBuild.JOOQ_VERSION))
            .copy("schema.sql", "src/main/jooq/schema.sql");

        BuildResult result = build.build("compileDbJava", "--configuration-cache", "--configuration-cache-problems=fail");

        assertThat(result.task(":generateJooqFromSnapshot").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(result.task(":compileDbJava").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(build.exists("build/classes/java/db/com/example/jooq/tables/Orders.class")).isTrue();
        assertThat(build.build("compileJava", "--dry-run").getOutput()).contains(":compileJava SKIPPED").doesNotContain(":generateJooqFromSnapshot");
    }

    /** A consumer with a generator strategy in the source set {@code codegen}, which is on the generation's worker classpath. */
    private ConsumerBuild strategyConsumer()
    {
        return new ConsumerBuild(dir)
            .settings("")
            .buildScript(ConsumerBuild.JOOQ_VERSION, """
                val codegen = sourceSets.create("codegen")

                dependencies {
                    "codegenImplementation"("org.jooq:jooq-codegen:%s")
                    jooqSchemaSnapshotTooling(codegen.output)
                }

                jooqSchemaSnapshot {
                    dialect = "mysql"
                    codegenConfiguration = layout.projectDirectory.file("src/main/jooq/codegen.xml")
                }
                """.formatted(ConsumerBuild.JOOQ_VERSION))
            .copy("schema.sql", "src/main/jooq/schema.sql")
            .write("src/main/jooq/codegen.xml", """
                <configuration xmlns="http://www.jooq.org/xsd/jooq-codegen-3.21.0.xsd">
                  <generator>
                    <strategy>
                      <name>com.example.codegen.SuffixStrategy</name>
                    </strategy>
                  </generator>
                </configuration>
                """)
            .write("src/codegen/java/com/example/codegen/SuffixStrategy.java", """
                package com.example.codegen;

                import org.jooq.codegen.DefaultGeneratorStrategy;
                import org.jooq.meta.Definition;
                import org.jooq.meta.TableDefinition;

                public class SuffixStrategy extends DefaultGeneratorStrategy {
                    @Override
                    public String getJavaClassName(Definition definition, Mode mode) {
                        String name = super.getJavaClassName(definition, mode);
                        return definition instanceof TableDefinition && mode == Mode.DEFAULT ? name + "FromStrategy" : name;
                    }
                }
                """);
    }

}
