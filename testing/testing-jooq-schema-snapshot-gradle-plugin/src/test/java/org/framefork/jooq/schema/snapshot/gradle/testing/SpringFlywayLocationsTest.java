package org.framefork.jooq.schema.snapshot.gradle.testing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.gradle.testkit.runner.BuildResult;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** {@code migrations { flyway { locationsFromSpringConfig } }}. The tests that export start a MySQL container and need Docker. */
class SpringFlywayLocationsTest
{

    private static final String SPRING_CONFIG = "src/main/resources/application.yml";
    private static final String OPTION = "locationsFromSpringConfig = file(\"" + SPRING_CONFIG + "\")";
    private static final String[] CONFIGURATION_CACHE = {"--configuration-cache", "--configuration-cache-problems=fail"};

    /** Stands for a secret next to the locations in a file. */
    private static final String SECRET = "hunter2secretmarker";

    @TempDir
    Path dir;

    @Test
    void migratesTheLocationsOfTheFileAndFollowsAnEditOfItWithTheConfigurationCache()
    {
        ConsumerBuild build = consumer(OPTION)
            .write(SPRING_CONFIG, """
                spring:
                  flyway:
                    locations:
                      - classpath:db/one
                      - filesystem:db/two
                """)
            .write("src/main/resources/db/one/V1__one.sql", table("one"))
            .write("db/two/V2__two.sql", table("two"))
            .write("src/main/resources/db/three/V3__three.sql", table("three"))
            .write("src/main/resources/db/migration/V4__decoy.sql", table("decoy"));

        BuildResult exported = build.build(withConfigurationCache("exportJooqSnapshot"));
        assertThat(exported.getOutput()).contains("Configuration cache entry stored.");
        assertThat(exported.task(":resolveSpringFlywayLocations").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        assertThat(build.read("src/main/jooq/schema.sql"))
            .contains("CREATE TABLE `app`.`one`", "CREATE TABLE `app`.`two`")
            .doesNotContain("`three`", "`decoy`");

        assertThat(build.build(withConfigurationCache("verifyJooqSnapshot")).task(":verifyJooqSnapshot").getOutcome()).isEqualTo(TaskOutcome.SUCCESS);
        BuildResult reused = build.build(withConfigurationCache("verifyJooqSnapshot"));
        assertThat(reused.getOutput()).contains("Reusing configuration cache.");
        assertThat(reused.task(":verifyJooqSnapshot").getOutcome()).isEqualTo(TaskOutcome.UP_TO_DATE);

        build.write(SPRING_CONFIG, "spring.flyway.locations: classpath:db/one, classpath:db/three\n");
        BuildResult stale = build.buildAndFail(withConfigurationCache("verifyJooqSnapshot"));
        assertThat(stale.getOutput()).contains("Reusing configuration cache.", "  missing: app.three", "  not produced any more: app.two");

        BuildResult again = build.build(withConfigurationCache("exportJooqSnapshot"));
        assertThat(again.getOutput()).contains("Reusing configuration cache.");
        assertThat(build.read("src/main/jooq/schema.sql")).contains("CREATE TABLE `app`.`one`", "CREATE TABLE `app`.`three`").doesNotContain("`two`");
    }

    @Test
    void addsTheLocationsOfTheBuildScriptAndLooksInTheGivenResourceRoots()
    {
        ConsumerBuild build = consumer(OPTION + "\n" + "springResourceRoots.from(\"shared/resources\")\n" + "locations.from(\"db/given\")")
            .write(SPRING_CONFIG, "server.port: 8080\n")
            .write("src/main/resources/db/migration/V1__one.sql", table("one"))
            .write("shared/resources/db/migration/V2__two.sql", table("two"))
            .write("db/given/V3__three.sql", table("three"));

        build.build("exportJooqSnapshot");

        assertThat(build.read("src/main/jooq/schema.sql")).contains("CREATE TABLE `app`.`one`", "CREATE TABLE `app`.`two`", "CREATE TABLE `app`.`three`");
    }

    @Test
    void aLocationThatIsNowhereFailsBeforeTheDatabaseStarts()
    {
        ConsumerBuild build = consumer(OPTION).write(SPRING_CONFIG, "spring.flyway.locations: classpath:db/mistyped\n");

        BuildResult result = build.buildAndFail("exportJooqSnapshot");

        assertThat(result.task(":resolveSpringFlywayLocations").getOutcome()).isEqualTo(TaskOutcome.FAILED);
        assertThat(result.task(":exportJooqSnapshot")).isNull();
        assertThat(result.getOutput()).contains("The Flyway location 'classpath:db/mistyped' in ", "application.yml names a directory that is in none of the resource roots [",
            "add its resource root to springResourceRoots");
    }

    @Test
    void aFileThatDoesNotExistFails()
    {
        BuildResult result = consumer(OPTION).buildAndFail("exportJooqSnapshot");

        assertThat(result.task(":exportJooqSnapshot")).isNull();
        assertThat(result.getOutput()).contains("springConfig", "application.yml", "doesn't exist");
    }

    @Test
    void theOptionAloneTurnsFlywayOn()
    {
        ConsumerBuild build = consumer("").write(SPRING_CONFIG, "spring.flyway.locations: classpath:db/one\n");
        build.write("src/main/resources/db/one/V1__one.sql", table("one"));
        build.write("build.gradle.kts", build.read("build.gradle.kts").replaceFirst("flyway \\{\\s*}", "flyway." + OPTION.replace("$", "\\$")));
        assertThat(build.read("build.gradle.kts")).contains("flyway." + OPTION).doesNotContain("flyway {");

        build.build("exportJooqSnapshot");

        assertThat(build.read("src/main/jooq/schema.sql")).contains("CREATE TABLE `app`.`one`");
    }

    @Test
    void theOptionAndFlywaysOwnPropertyForTheLocationsFailTogether()
    {
        ConsumerBuild build = consumer(OPTION + "\nproperties.put(\"flyway.locations\", \"filesystem:db/other\")").write(SPRING_CONFIG, "spring.flyway.locations: filesystem:src\n");

        BuildResult result = build.buildAndFail("exportJooqSnapshot");

        assertThat(result.getOutput()).contains("jooqSchemaSnapshot { migrations { flyway { } } } sets locationsFromSpringConfig and also the property flyway.locations, which would replace the"
            + " locations of the file. Remove one of them.");
    }

    @Test
    void resolvingWithoutTheOptionSaysWhatToSet()
    {
        BuildResult result = consumer("").buildAndFail("resolveSpringFlywayLocations");

        assertThat(result.getOutput()).contains("There is no Spring Boot configuration file to read. Set jooqSchemaSnapshot { migrations { flyway { locationsFromSpringConfig } } }.");
    }

    @Test
    void nothingOfTheFileExceptTheLocationsIsLoggedOrStored() throws IOException
    {
        Map<String, String> contents = Map.of(
            "reserved.yml", "password: @" + SECRET + "\n",
            "unclosed.yml", "password: \"" + SECRET + "\nuser: app\n",
            "colon.yml", "password: " + SECRET + ": x\n",
            "duplicate.yml", SECRET + ": 1\n" + SECRET + ": 2\n",
            "number.yml", "password: !!int " + SECRET + "\n",
            "escape.properties", "password=" + SECRET + "\\uXYZ\n",
            "location.yml", "password: " + SECRET + "\nspring.flyway.locations: classpath:db/mistyped\n",
            "readable.yml", "password: " + SECRET + "\nspring.flyway.locations: filesystem:config\n");
        for (Map.Entry<String, String> file : contents.entrySet()) {
            ConsumerBuild build = consumer(dir.resolve(file.getKey()), "locationsFromSpringConfig = file(\"config/" + file.getKey() + "\")");
            build.write("config/" + file.getKey(), file.getValue());
            // Unencrypted, or a search of the entries would find nothing at all.
            String[] arguments = {"resolveSpringFlywayLocations", "--info", CONFIGURATION_CACHE[0], CONFIGURATION_CACHE[1], "-Dorg.gradle.internal.configuration-cache.encryption=false"};

            BuildResult result = file.getKey().equals("readable.yml") ? build.build(arguments) : build.buildAndFail(arguments);

            assertThat(result.getOutput()).as(file.getKey()).contains("config/" + file.getKey()).doesNotContain(SECRET);
            assertThat(filesWith(build.dir.resolve(".gradle/configuration-cache"), file.getKey())).as("the search finds the name of %s", file.getKey()).isNotEmpty();
            assertThat(filesWith(build.dir, SECRET)).as(file.getKey()).containsExactly(build.dir.resolve("config/" + file.getKey()));
        }
    }

    /** The files under the directory that contain the text. The last character may be missing: the configuration cache sets a bit on a string's last byte. */
    private static List<Path> filesWith(Path directory, String text) throws IOException
    {
        String searched = text.substring(0, text.length() - 1);
        try (Stream<Path> files = Files.walk(directory)) {
            List<Path> found = new ArrayList<>();
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                if (Files.readString(file, StandardCharsets.ISO_8859_1).contains(searched)) {
                    found.add(file);
                }
            }
            return found;
        }
    }

    @Test
    void onlyABuildWithTheOptionResolvesSnakeYamlAndTheLocations()
    {
        String printClasspath = """

            tasks.register("printDatabaseClasspath") {
                val files = configurations.named("jooqSchemaSnapshotDatabaseClasspath").map { classpath -> classpath.files.map { it.name } }
                doLast { println("DATABASE CLASSPATH " + files.get()) }
            }
            """;
        ConsumerBuild without = consumer("");
        without.write("build.gradle.kts", without.read("build.gradle.kts") + printClasspath);
        assertThat(without.build("printDatabaseClasspath").getOutput()).contains("DATABASE CLASSPATH [", "flyway-mysql-").doesNotContain("snakeyaml");
        assertThat(without.build("exportJooqSnapshot", "verifyJooqSnapshot", "--dry-run").getOutput())
            .contains(":exportJooqSnapshot SKIPPED", ":verifyJooqSnapshot SKIPPED")
            .doesNotContain(":resolveSpringFlywayLocations");

        ConsumerBuild with = consumer(OPTION);
        with.write("build.gradle.kts", with.read("build.gradle.kts") + printClasspath);
        assertThat(with.build("printDatabaseClasspath").getOutput()).contains("snakeyaml-");
        assertThat(with.build("verifyJooqSnapshot", "--dry-run").getOutput()).contains(":resolveSpringFlywayLocations SKIPPED", ":verifyJooqSnapshot SKIPPED");
        assertThat(with.build("generateJooqFromSnapshot", "--dry-run").getOutput()).doesNotContain(":resolveSpringFlywayLocations");
    }

    private ConsumerBuild consumer(String flyway)
    {
        return consumer(dir, flyway);
    }

    private static ConsumerBuild consumer(Path dir, String flyway)
    {
        return new ConsumerBuild(dir).settings("").buildScript(ConsumerBuild.JOOQ_VERSION, """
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
                        %s
                    }
                }
                dump {
                    excludes = listOf("app\\\\.flyway_schema_history")
                }
            }
            """.formatted(ConsumerBuild.MYSQL_IMAGE, flyway));
    }

    private static String table(String name)
    {
        return "CREATE TABLE " + name + " (id int NOT NULL, PRIMARY KEY (id));\n";
    }

    private static String[] withConfigurationCache(String task)
    {
        return new String[] {task, CONFIGURATION_CACHE[0], CONFIGURATION_CACHE[1]};
    }

}
