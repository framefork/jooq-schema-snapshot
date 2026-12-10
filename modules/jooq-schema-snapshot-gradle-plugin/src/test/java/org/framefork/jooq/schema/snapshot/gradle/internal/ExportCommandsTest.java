package org.framefork.jooq.schema.snapshot.gradle.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExportCommandsTest
{

    @TempDir
    Path dir;

    @Test
    void aGradleRootBelowTheRepositoryRootGetsACdPrefix() throws IOException
    {
        Files.createDirectories(dir.resolve(".git"));
        Path gradleRoot = Files.createDirectories(dir.resolve("services/app"));

        assertThat(ExportCommands.suggested(gradleRoot, ":schema:exportJooqSnapshot")).isEqualTo("cd services/app && ./gradlew :schema:exportJooqSnapshot");
    }

    @Test
    void aWorktreesGitFileMarksTheRepositoryRootToo() throws IOException
    {
        Files.writeString(dir.resolve(".git"), "gitdir: /elsewhere\n");
        Path gradleRoot = Files.createDirectories(dir.resolve("app"));

        assertThat(ExportCommands.suggested(gradleRoot, ":exportJooqSnapshot")).isEqualTo("cd app && ./gradlew :exportJooqSnapshot");
    }

    @Test
    void theGradleRootAtTheRepositoryRootGetsNoPrefix() throws IOException
    {
        Files.createDirectories(dir.resolve(".git"));

        assertThat(ExportCommands.suggested(dir, ":exportJooqSnapshot")).isEqualTo("./gradlew :exportJooqSnapshot");
    }

    @Test
    void theNearestGitWins() throws IOException
    {
        Files.createDirectories(dir.resolve(".git"));
        Files.createDirectories(dir.resolve("nested/.git"));
        Path gradleRoot = Files.createDirectories(dir.resolve("nested/app"));

        assertThat(ExportCommands.suggested(gradleRoot, ":exportJooqSnapshot")).isEqualTo("cd app && ./gradlew :exportJooqSnapshot");
    }

    @Test
    void aDirectoryNameTheShellWouldSplitIsQuoted() throws IOException
    {
        Files.createDirectories(dir.resolve(".git"));
        Path gradleRoot = Files.createDirectories(dir.resolve("my app's build"));

        assertThat(ExportCommands.suggested(gradleRoot, ":exportJooqSnapshot")).isEqualTo("cd 'my app'\\''s build' && ./gradlew :exportJooqSnapshot");
    }
}
