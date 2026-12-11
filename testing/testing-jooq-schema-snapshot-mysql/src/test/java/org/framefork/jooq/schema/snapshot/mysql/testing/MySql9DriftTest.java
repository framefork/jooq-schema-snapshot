package org.framefork.jooq.schema.snapshot.mysql.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The drift suite on the newest MySQL 9 release. */
class MySql9DriftTest extends MySqlDriftSuite
{

    @Override
    String image()
    {
        return "mysql:9.7.4";
    }

    @Override
    void extendTheFixture() throws SQLException
    {
        try (Connection connection = root(); Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE `app`.`sites` ADD COLUMN `embedding` vector(3) DEFAULT NULL, ADD COLUMN `any_embedding` vector NOT NULL COMMENT 'of any size'");
            statement.execute("CREATE OR REPLACE VIEW `app`.`site_list` AS SELECT * FROM `app`.`sites`");
        }
    }

    @Test
    void aJavaScriptRoutineHasASignatureButNoBodyInADump(@TempDir Path liveDir) throws Exception
    {
        DumpOptions.Builder options = DumpOptions.builder().schemas("scripts");
        try (Connection connection = root(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE `scripts`");
            try {
                statement.execute("CREATE FUNCTION `scripts`.`twice`(a INT) RETURNS INT LANGUAGE JAVASCRIPT DETERMINISTIC AS $$ return a * 2; $$");
                statement.execute("CREATE FUNCTION `scripts`.`embedding`(v VECTOR(5)) RETURNS VECTOR(3) NO SQL RETURN NULL");

                Path signatures = dump(options.build(), "scripts.sql");
                assertThat(Files.readString(signatures)).doesNotContain("return a").contains("CREATE FUNCTION `scripts`.`twice`(");
                assertModelsEqual(signatures, liveModel(liveDir, List.of("scripts")));

                assertThatThrownBy(() -> dump(options.routines(DumpMode.FULL).build(), "scripts-full.sql"))
                    .isInstanceOf(SQLException.class)
                    .hasMessage("The function scripts.twice is written in JAVASCRIPT. The routine mode full dumps only routines written in SQL: exclude it from the dump, or use the mode signatures");
            } finally {
                statement.execute("DROP DATABASE `scripts`");
            }
        }
    }
}
