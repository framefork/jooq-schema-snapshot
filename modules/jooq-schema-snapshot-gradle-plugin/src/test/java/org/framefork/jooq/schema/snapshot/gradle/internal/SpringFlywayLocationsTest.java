package org.framefork.jooq.schema.snapshot.gradle.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.gradle.api.GradleException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SpringFlywayLocationsTest
{

    @TempDir
    Path dir;

    private Path first;
    private Path second;

    @BeforeEach
    void roots() throws IOException
    {
        first = Files.createDirectories(dir.resolve("first"));
        second = Files.createDirectories(dir.resolve("second"));
    }

    @Test
    void findsAClasspathLocationInEveryRootThatHasIt() throws IOException
    {
        Path inFirst = Files.createDirectories(first.resolve("db/migration"));
        Path inSecond = Files.createDirectories(second.resolve("db/migration"));
        Path onlyInSecond = Files.createDirectories(second.resolve("db/more"));

        assertThat(resolve("classpath:db/migration", "classpath:/db/more/")).containsExactly(inFirst, inSecond, onlyInSecond);
        assertThat(resolve("db/migration")).as("no prefix means classpath:").containsExactly(inFirst, inSecond);
    }

    @Test
    void findsAFilesystemLocationFromTheProjectDirectory() throws IOException
    {
        Path directory = Files.createDirectories(dir.resolve("db/migration"));

        assertThat(resolve("filesystem:db/migration", "filesystem:./db/../db/migration", "filesystem:" + directory)).containsExactly(directory);
    }

    @Test
    void replacesTheVendor() throws IOException
    {
        Path directory = Files.createDirectories(first.resolve("db/mysql/migration"));

        assertThat(resolve("classpath:db/{vendor}/migration")).containsExactly(directory);
    }

    @Test
    void theVendorOfAnUnknownDialectFails()
    {
        SpringFlywayLocations locations = new SpringFlywayLocations(dir.resolve("application.yml"), dir, List.of(first), "other", null);

        assertThatThrownBy(() -> locations.directories(List.of("classpath:db/{vendor}"))).isInstanceOf(GradleException.class)
            .hasMessageContaining("'classpath:db/{vendor}' in " + dir.resolve("application.yml")).hasMessageContaining("for the dialect other");
    }

    @Test
    void everyLocationThatCannotBeFoundFailsNamingTheLocationAndTheFile() throws IOException
    {
        Files.createDirectories(first.resolve("db/migration"));
        Files.writeString(first.resolve("db/script.sql"), "");
        Files.createDirectories(dir.resolve("outside"));

        Map.ofEntries(
            Map.entry("classpath:db/mistyped", "is in none of the resource roots [" + first + ", " + second + "]"),
            Map.entry("classpath:db/script.sql", "is in none of the resource roots"),
            Map.entry("classpath:../outside", "is in none of the resource roots"),
            Map.entry("db/mistyped", "is in none of the resource roots"),
            Map.entry("filesystem:db/mistyped", "names " + dir.resolve("db/mistyped") + ", which is not a directory"),
            Map.entry("filesystem:first/db/script.sql", "which is not a directory"),
            Map.entry("classpath:${dir}", "has a placeholder"),
            Map.entry("${LOCATION:classpath:db/migration}", "has a placeholder"),
            Map.entry("classpath:db/*", "has a wildcard"),
            Map.entry("classpath*:db/migration", "has a wildcard"),
            Map.entry("classpath:db/migratio?", "has a wildcard"),
            Map.entry("s3:bucket", "has a prefix other than"),
            Map.entry("Classpath:db/migration", "has a prefix other than")
        ).forEach((location, problem) -> assertThatThrownBy(() -> resolve("classpath:db/migration", location)).as(location)
            .isInstanceOf(GradleException.class)
            .hasMessageContaining("'" + location + "' in " + dir.resolve("application.yml"))
            .hasMessageContaining(problem));
    }

    @Test
    void withoutLocationsSpringsDefaultAppliesAndTheErrorSaysSo() throws IOException
    {
        assertThatThrownBy(() -> resolve()).isInstanceOf(GradleException.class)
            .hasMessageStartingWith(dir.resolve("application.yml") + " sets no spring.flyway.locations, and Spring Boot's default 'classpath:db/migration' names a directory"
                + " that is in none of the resource roots [" + first + ", " + second + "]");

        Path directory = Files.createDirectories(first.resolve("db/migration"));
        assertThat(resolve()).containsExactly(directory);
    }

    private Set<Path> resolve(String... locations)
    {
        return new SpringFlywayLocations(dir.resolve("application.yml"), dir, List.of(first, second), "mysql", "mysql").directories(List.of(locations));
    }

}
