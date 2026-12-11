package org.framefork.jooq.schema.snapshot.mysql;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MySqlRoutineDumperTest
{

    @Test
    void theBodyOfAShowCreateStatementStartsBehindItsParameterListItsTypeAndItsComment()
    {
        assertThat(MySqlRoutineDumper.body("CREATE DEFINER=`ro(ot`@`%` PROCEDURE `p`()\nSELECT 1", "")).isEqualTo("SELECT 1");
        assertThat(MySqlRoutineDumper.body("""
            CREATE DEFINER=`root`@`%` FUNCTION `f`(x enum('a)','it\\'s',"b)") /* ) ' */, -- ) don't
              y int # ) don't
              , `z)` decimal(10,2)) RETURNS varchar(20) CHARSET latin1
                READS SQL DATA
                DETERMINISTIC
                SQL SECURITY INVOKER
                COMMENT 'it\\'s a \\\\ comment;\\nDEFINER'
            BEGIN
              RETURN 'COMMENT';
            END""", "STRICT_TRANS_TABLES")).isEqualTo("""
                READS SQL DATA
                DETERMINISTIC
                SQL SECURITY INVOKER
            BEGIN
              RETURN 'COMMENT';
            END""");
    }

    @Test
    void theParameterListIsReadInTheSqlModeOfTheRoutine()
    {
        assertThat(MySqlRoutineDumper.body("CREATE DEFINER=\"root\"@\"%\" PROCEDURE \"p\"(\"x\\\" int, y enum('\\'))\nSELECT ')'", "ANSI_QUOTES,NO_BACKSLASH_ESCAPES")).isEqualTo("SELECT ')'");
        assertThat(MySqlRoutineDumper.body("CREATE DEFINER=\"root\"@\"%\" PROCEDURE \"p\"(\"x\\\" int, y enum('\\')'))\nSELECT ')'", "ANSI_QUOTES")).isEqualTo("SELECT ')'");
        assertThat(MySqlRoutineDumper.body("CREATE DEFINER=`root`@`%` PROCEDURE `p`(y enum(\"\\\")\"))\nSELECT ')'", "")).isEqualTo("SELECT ')'");
    }

    @Test
    void theLineEndsOfABodyDoNotDependOnWhoWroteIt()
    {
        assertThat(MySqlRoutineDumper.body("CREATE DEFINER=`root`@`%` PROCEDURE `p`(a int,\r\nb int)\r\nBEGIN\r\nEND", "")).isEqualTo("BEGIN\nEND");
    }

    @Test
    void theDelimiterOfABlockIsInNoPartOfItsStatement()
    {
        assertThat(MySqlRoutineDumper.block("BEGIN END")).isEqualTo("DELIMITER ;;\nBEGIN END\n;;\nDELIMITER ");
        assertThat(MySqlRoutineDumper.block("SELECT ';;'")).isEqualTo("DELIMITER $$\nSELECT ';;'\n$$\nDELIMITER ");
        assertThat(MySqlRoutineDumper.block("SELECT ';; $$ // $3$'")).isEqualTo("DELIMITER $4$\nSELECT ';; $$ // $3$'\n$4$\nDELIMITER ");
    }
}
