package org.framefork.jooq.schema.snapshot.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jooq.util.xml.jaxb.Parameter;
import org.jooq.util.xml.jaxb.ParameterMode;
import org.jooq.util.xml.jaxb.Routine;
import org.jooq.util.xml.jaxb.RoutineType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MySqlRoutineReaderTest
{

    @TempDir
    Path dir;

    @Test
    void readsTheSignatureAndTheCommentOfARoutine() throws IOException
    {
        InformationSchema info = read("""
            CREATE FUNCTION `app`.`discount`(
              `rate` decimal(5,2),
              `kind` enum('a;','it''s') CHARACTER SET latin1 COLLATE latin1_bin
            ) RETURNS bigint unsigned
                COMMENT 'it''s a; COMMENT\\n '
                NO SQL
            RETURN (SELECT 1 UNION ALL SELECT 2);

            CREATE PROCEDURE `app`.`sto``p`(
              IN `a@b` tinyint(1),
              OUT `out` varchar(10),
              INOUT `x` int(5) unsigned zerofill
            )
            SIGNAL SQLSTATE '45000';

            CREATE PROCEDURE `other`.`none`()
            SIGNAL SQLSTATE '45000';
            """);

        assertThat(info.getSchemata()).extracting(schema -> schema.getSchemaName()).containsExactly("app", "other");
        assertThat(info.getTables()).isEmpty();
        assertThat(info.getRoutines()).extracting(Routine::getRoutineName).containsExactly("discount", "sto`p", "none");
        assertThat(info.getRoutines()).extracting(Routine::getRoutineType).containsExactly(RoutineType.FUNCTION, RoutineType.PROCEDURE, RoutineType.PROCEDURE);
        assertThat(info.getRoutines()).extracting(Routine::getComment).containsExactly("it's a; COMMENT\n ", "", "");
        assertThat(info.getRoutines()).extracting(Routine::getDataType).containsExactly("bigintunsigned", null, null);
        assertThat(info.getParameters()).extracting(p -> p.getSpecificName() + " " + p.getOrdinalPosition() + " " + p.getParameterName() + " " + p.getDataType() + " "
            + p.getCharacterMaximumLength() + " " + p.getNumericPrecision() + " " + p.getNumericScale()).containsExactly(
            "discount 1 rate decimal 0 5 2",
            "discount 2 kind enum 4 0 0",
            "sto`p 1 ab tinyint 0 3 0",
            "sto`p 2 out varchar 10 0 0",
            "sto`p 3 x intunsigned 0 10 0");
        assertThat(info.getParameters()).extracting(Parameter::getParameterMode)
            .containsExactly(ParameterMode.IN, ParameterMode.IN, ParameterMode.IN, ParameterMode.OUT, ParameterMode.INOUT);
    }

    @Test
    void theSpecificNameTellsAFunctionFromAProcedureOfTheSameNameAndTheOrderIsMySqls() throws IOException
    {
        InformationSchema info = read("""
            CREATE FUNCTION `app`.`f_a`() RETURNS int
            RETURN 1;

            CREATE PROCEDURE `app`.`fa`()
            SELECT 1;

            CREATE FUNCTION `app`.`fa`() RETURNS int
            RETURN 1;

            CREATE PROCEDURE `app`.`FA`()
            SELECT 1;

            CREATE PROCEDURE `app`.`fáb`()
            SELECT 1;
            """);

        assertThat(info.getRoutines()).extracting(Routine::getSpecificName).containsExactly("fa__FUNCTION", "fa__PROCEDURE", "FA", "fáb", "f_a");
    }

    @Test
    void aDelimiterBlockIsOneStatementWhateverItsBodyHolds() throws IOException
    {
        String snapshot = """
            CREATE TABLE `app`.`t` (
              `id` int NOT NULL
            ) ENGINE=InnoDB;

            DELIMITER $$
            CREATE PROCEDURE `app`.`p`(
              IN `a` int
            )
                MODIFIES SQL DATA
            BEGIN
              -- @column `x` int
              -- don't;
              SELECT ';', '$$';
            CREATE TABLE `app`.`decoy` (
              `id` int NOT NULL
            );
            DELIMITER ;
            ;;
            END -- $$
            $$
            DELIMITER ;

            CREATE FUNCTION `app`.`f`() RETURNS int
            RETURN 1;
            """;

        assertThat(MySqlDdlReader.statements("schema.sql", snapshot)).extracting(SnapshotStatement::qualifiedName).containsExactly("app.t", "app.p", "app.f");
        assertThat(MySqlDdlReader.statements("schema.sql", snapshot)).extracting(SnapshotStatement::line).containsExactly(1, 5, 23);
        assertThat(MySqlDdlReader.statements("schema.sql", snapshot).get(1).text()).startsWith("DELIMITER $$\nCREATE PROCEDURE").endsWith("END -- $$\n$$\nDELIMITER ;");
        InformationSchema info = read(snapshot.replace("\n", "\r\n"));
        assertThat(info.getTables()).extracting(table -> table.getTableName()).containsExactly("t");
        assertThat(info.getRoutines()).extracting(Routine::getRoutineName).containsExactly("f", "p");
        assertThat(info.getParameters()).hasSize(1);
    }

    @Test
    void failsOnWhatItDoesNotKnowWithTheFileAndTheLine()
    {
        assertFailure("\nCREATE PROCEDURE `app`.`p`(\n  IN `a` hyper(1)\n)\nSELECT 1;\n", "schema.sql:2: the reader does not support the type hyper in a routine");
        assertFailure("CREATE PROCEDURE `app`.`p`(IN `a` int DEFAULT 1)\nSELECT 1;\n", "schema.sql:1: expected ,, got DEFAULT");
        assertFailure("CREATE PROCEDURE `app`.`p`(VARIADIC `a` int)\nSELECT 1;\n", "expected IN, OUT, INOUT or a parameter's name, got VARIADIC");
        assertFailure("CREATE FUNCTION `app`.`f`()\nRETURN 1;\n", "schema.sql:1: expected RETURNS, got RETURN");
        assertFailure("CREATE PROCEDURE `app`.`p`()\nSELECT 1;\n\nCREATE PROCEDURE `app`.`p`()\nSELECT 2;\n", "app.p is defined twice: schema.sql:1 and schema.sql:4");
        assertFailure("-- @column `a` int\nCREATE PROCEDURE `app`.`p`()\nSELECT 1;\n", "schema.sql:1: a -- @column header belongs only above a CREATE VIEW");
        assertFailure("DELIMITER ;;\nCREATE PROCEDURE `app`.`p`()\nSELECT 1;\nDELIMITER ;\n", "schema.sql:1: no line ;; ends the statement of this DELIMITER block");
        assertFailure("DELIMITER ;;\nCREATE PROCEDURE `app`.`p`()\nSELECT 1\n;;\nCREATE PROCEDURE `app`.`q`()\n;;\nDELIMITER ;\n", "schema.sql:5: expected DELIMITER ; after the statement");
    }

    private void assertFailure(String snapshot, String message)
    {
        assertThatThrownBy(() -> read(snapshot)).isInstanceOf(MySqlDdlException.class).hasMessageContaining(message);
    }

    private InformationSchema read(String snapshot) throws IOException
    {
        Path file = dir.resolve("schema.sql");
        Files.writeString(file, snapshot);
        return MySqlDdlReader.read(file).informationSchema();
    }
}
