package org.framefork.jooq.schema.snapshot.gradle.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SqlScriptsMigrationRunnerTest
{

    @TempDir
    Path dir;

    @Test
    void takesTheSqlFilesDirectlyInADirectoryAndOrdersEverythingByFileName() throws Exception
    {
        Path scripts = Files.createDirectories(dir.resolve("scripts"));
        Files.writeString(scripts.resolve("02_second.sql"), "");
        Files.writeString(scripts.resolve("01_first.sql"), "");
        Files.writeString(scripts.resolve("notes.txt"), "");
        Files.writeString(Files.createDirectories(scripts.resolve("nested")).resolve("00_nested.sql"), "");
        Path single = Files.writeString(dir.resolve("03_single.sql"), "");

        assertThat(SqlScriptsMigrationRunner.scripts(single + "\n" + scripts + "\n"))
            .containsExactly(scripts.resolve("01_first.sql"), scripts.resolve("02_second.sql"), single);
    }

}
