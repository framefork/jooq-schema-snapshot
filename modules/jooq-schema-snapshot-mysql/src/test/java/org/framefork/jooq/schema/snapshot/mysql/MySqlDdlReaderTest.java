package org.framefork.jooq.schema.snapshot.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.framefork.jooq.schema.snapshot.PartialSnapshotReadResult;
import org.framefork.jooq.schema.snapshot.SnapshotReadResult;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.framefork.jooq.schema.snapshot.UntypedView;
import org.framefork.jooq.schema.snapshot.ViewColumnHeader;
import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.ForeignKeyRule;
import org.jooq.util.xml.jaxb.IdentityGeneration;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jooq.util.xml.jaxb.ReferentialConstraint;
import org.jooq.util.xml.jaxb.TableConstraint;
import org.jooq.util.xml.jaxb.TableConstraintType;
import org.jooq.util.xml.jaxb.TableType;
import org.jooq.util.xml.jaxb.View;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MySqlDdlReaderTest
{

    @TempDir
    Path dir;

    @Test
    void integerTypesKeepTheDisplayWidthAndUnsigned() throws IOException
    {
        write("s.t.sql", """
            CREATE TABLE `t` (
              `id` bigint unsigned NOT NULL AUTO_INCREMENT,
              `signed_id` bigint NOT NULL,
              `flag` tinyint(1) NOT NULL DEFAULT '0',
              `small` tinyint unsigned DEFAULT NULL,
              `count` int unsigned NOT NULL,
              `price` decimal(10,2) unsigned NOT NULL,
              `ratio` double DEFAULT NULL,
              `bits` bit(3) DEFAULT NULL,
              `width` float(7,4) DEFAULT NULL,
              `height` double(10,2) unsigned DEFAULT NULL,
              `created_at` datetime(6) NOT NULL,
              `name` varchar(255) COLLATE utf8mb4_unicode_ci NOT NULL COMMENT 'it''s a name',
              `body` mediumtext CHARACTER SET utf8mb4 COLLATE utf8mb4_bin,
              PRIMARY KEY (`id`)
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
            """);

        InformationSchema info = read();

        assertColumn(info, "id", "bigintunsigned", 0, 20, 0);
        assertThat(column(info, "id").isIsNullable()).isFalse();
        assertThat(column(info, "id").isIsIdentity()).isTrue();
        assertThat(column(info, "id").getIdentityGeneration()).isEqualTo(IdentityGeneration.BY_DEFAULT);
        assertColumn(info, "signed_id", "bigint", 0, 19, 0);
        assertColumn(info, "flag", "tinyint(1)", 0, 3, 0);
        assertColumn(info, "small", "tinyintunsigned", 0, 3, 0);
        assertThat(column(info, "small").isIsNullable()).isTrue();
        assertColumn(info, "count", "intunsigned", 0, 10, 0);
        assertColumn(info, "price", "decimal", 0, 10, 2);
        assertColumn(info, "ratio", "double", 0, 22, 0);
        assertColumn(info, "width", "float", 0, 7, 4);
        assertColumn(info, "height", "double", 0, 10, 2);
        assertColumn(info, "bits", "bit", 0, 3, 0);
        assertColumn(info, "created_at", "datetime", 0, 6, 0);
        assertColumn(info, "name", "varchar", 255, 0, 0);
        assertColumn(info, "body", "mediumtext", 16777215, 0, 0);
        assertThat(info.getColumns()).extracting(Column::getOrdinalPosition).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13);
    }

    @Test
    void aViewWithThePlaceholderSelectHasItsColumnsAndNoDefinition() throws IOException
    {
        write("schema.sql", """
            -- @column `id` bigint unsigned NOT NULL
            -- @column `a``b, ` varchar(10) DEFAULT NULL
            CREATE VIEW `s`.`v` AS select NULL AS `id`, NULL AS `a``b, ` from DUAL where false;

            -- @column `id` binary(0) DEFAULT NULL
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `s`.`w` AS select NULL AS `id` from DUAL;

            -- @column `id` binary(0) DEFAULT NULL
            -- @column `total` binary(0) DEFAULT NULL
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `s`.`x` AS select NULL AS `id`,NULL AS `total` from DUAL  where false;
            """);

        InformationSchema info = read();

        assertThat(info.getTables()).extracting(table -> table.getTableName() + " " + table.getTableType()).containsExactly("v VIEW", "w VIEW", "x VIEW");
        assertThat(info.getColumns()).extracting(Column::getColumnName).containsExactly("id", "a`b, ", "id", "id", "total");
        assertThat(info.getViews()).extracting(View::getTableName).as("the views with a definition").containsExactly("w", "x");
    }

    @Test
    void typesThatJooqReadsOnlyByTheirNameHaveTheUserTypeMySqlDatabaseGivesThem() throws IOException
    {
        write("s.t.sql", """
            CREATE TABLE `t` (
              `flags` set('a','it''s') NOT NULL DEFAULT 'a',
              `founded` year DEFAULT '2020',
              `tiny` tinytext CHARACTER SET latin1,
              `icon` tinyblob,
              `photo` blob DEFAULT (_utf8mb4'x'),
              `plan` mediumblob NOT NULL,
              `anywhere` geometry DEFAULT NULL,
              `position` point NOT NULL /*!80003 SRID 4326 */ COMMENT 'where',
              `embedding` vector(3) DEFAULT NULL
            ) ENGINE=InnoDB;
            """);

        InformationSchema info = read();

        assertColumn(info, "flags", "set", 6, 0, 0);
        assertColumn(info, "founded", "year", 0, 0, 0);
        assertThat(column(info, "founded").getColumnDefault()).isEqualTo("2020");
        assertColumn(info, "tiny", "tinytext", 255, 0, 0);
        assertColumn(info, "icon", "tinyblob", 255, 0, 0);
        assertColumn(info, "photo", "blob", 65535, 0, 0);
        assertThat(column(info, "photo").getColumnDefault()).isEqualTo("_utf8mb4\\'x\\'");
        assertColumn(info, "plan", "mediumblob", 16777215, 0, 0);
        assertColumn(info, "anywhere", "geometry", 0, 0, 0);
        assertColumn(info, "position", "point", 0, 0, 0);
        assertThat(column(info, "position").getComment()).isEqualTo("where");
        assertColumn(info, "embedding", "vector", 12, 0, 0);
        assertThat(info.getColumns()).filteredOn(c -> c.getUdtName() != null).extracting(c -> c.getUdtSchema() + "." + c.getUdtName())
            .containsExactly("s.t_position", "s.t_embedding");
    }

    @Test
    void defaultsAreStoredAsInformationSchemaReportsThem() throws IOException
    {
        write("s.t.sql", """
            CREATE TABLE `t` (
              `quoted` varchar(20) NOT NULL DEFAULT 'it''s',
              `backslash` varchar(20) NOT NULL DEFAULT 'a\\\\b',
              `number` int NOT NULL DEFAULT '-1',
              `none` int DEFAULT NULL,
              `no_default` int NOT NULL,
              `ts` datetime(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
              `bit` bit(1) NOT NULL DEFAULT b'0',
              `rules` json NOT NULL DEFAULT (json_object(_utf8mb4'rules',json_array())),
              `day` date NOT NULL DEFAULT (curdate()),
              `total` int GENERATED ALWAYS AS ((`number` + 1)) VIRTUAL
            ) ENGINE=InnoDB;
            """);

        InformationSchema info = read();

        assertThat(column(info, "quoted").getColumnDefault()).isEqualTo("it's");
        assertThat(column(info, "backslash").getColumnDefault()).isEqualTo("a\\b");
        assertThat(column(info, "number").getColumnDefault()).isEqualTo("-1");
        assertThat(column(info, "none").getColumnDefault()).isNull();
        assertThat(column(info, "no_default").getColumnDefault()).isNull();
        assertThat(column(info, "ts").getColumnDefault()).isEqualTo("CURRENT_TIMESTAMP(3)");
        assertThat(column(info, "bit").getColumnDefault()).isEqualTo("b'0'");
        // information_schema escapes the quotes of an expression default and of a generation expression.
        assertThat(column(info, "rules").getColumnDefault()).isEqualTo("json_object(_utf8mb4\\'rules\\',json_array())");
        assertThat(column(info, "day").getColumnDefault()).isEqualTo("curdate()");
        assertThat(column(info, "total").isIsGenerated()).isTrue();
        assertThat(column(info, "total").getGenerationExpression()).isEqualTo("(`number` + 1)");
        assertThat(column(info, "total").getGenerationOption()).isEqualTo("VIRTUAL");
    }

    @Test
    void expressionsHaveTheirBackslashesAndQuotesEscaped() throws IOException
    {
        write("s.t.sql", """
            CREATE TABLE `t` (
              `a` varchar(20) DEFAULT (concat(_utf8mb4'x\\\\y',_utf8mb4'it\\'s')),
              `b` int GENERATED ALWAYS AS (regexp_like(`a`,_utf8mb4'^\\\\d+$')) VIRTUAL,
              CONSTRAINT `c` CHECK ((`a` <> _utf8mb4'x\\ny'))
            ) ENGINE=InnoDB;
            """);

        InformationSchema info = read();

        assertThat(column(info, "a").getColumnDefault()).isEqualTo("concat(_utf8mb4\\'x\\\\\\\\y\\',_utf8mb4\\'it\\\\\\'s\\')");
        assertThat(column(info, "b").getGenerationExpression()).isEqualTo("regexp_like(`a`,_utf8mb4\\'^\\\\\\\\d+$\\')");
        assertThat(info.getCheckConstraints()).singleElement().satisfies(check -> assertThat(check.getCheckClause()).isEqualTo("(`a` <> _utf8mb4\\'x\\\\ny\\')"));
    }

    @Test
    void binaryDefaultsAreReadAsHexadecimalUpToTheFirstZeroByte() throws IOException
    {
        write("s.sql", """
            CREATE TABLE `s`.`t` (
              `padded` binary(4) NOT NULL DEFAULT 'ab\\0\\0',
              `text` varbinary(9) DEFAULT 'ž\\\\''\\n',
              `hex` varbinary(9) DEFAULT 0xFF410042,
              `zero` varbinary(9) DEFAULT 0x00FF,
              `empty` varbinary(9) DEFAULT '',
              `none` varbinary(9) DEFAULT NULL,
              `expression` varbinary(9) DEFAULT (_utf8mb4'ab')
            ) ENGINE=InnoDB;

            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `s`.`v` AS select `s`.`t`.`padded` AS `copied` from `s`.`t`;

            -- @column `typed` binary(4) NOT NULL DEFAULT '0x6162'
            CREATE VIEW `s`.`w` AS select NULL AS `typed` from DUAL where false;
            """);

        InformationSchema info = read();

        assertThat(info.getColumns()).extracting(Column::getColumnName, Column::getColumnDefault).containsExactly(tuple("padded", "0x6162"), tuple("text", "0xC5BE5C270A"),
            tuple("hex", "0xFF41"), tuple("zero", "0x"), tuple("empty", ""), tuple("none", null), tuple("expression", "_utf8mb4\\'ab\\'"), tuple("copied", "0x6162"), tuple("typed", "0x6162"));
    }

    @Test
    void theLengthOfATextColumnIsInCharactersOfItsCharacterSet() throws IOException
    {
        write("s.sql", """
            CREATE TABLE `s`.`t` (
              `a` tinytext,
              `b` text COLLATE utf16_bin,
              `c` mediumtext CHARACTER SET utf32 COLLATE utf32_general_ci,
              `d` longtext,
              `e` longtext CHARACTER SET utf8mb4,
              `f` text CHARACTER SET latin1,
              `g` blob
            ) ENGINE=InnoDB DEFAULT CHARSET=utf16 COLLATE=utf16_bin;

            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `s`.`v` AS select `s`.`t`.`a` AS `copied` from `s`.`t`;

            -- @column `typed` longtext CHARACTER SET ucs2 DEFAULT NULL
            CREATE VIEW `s`.`w` AS select NULL AS `typed` from DUAL where false;
            """);

        assertThat(read().getColumns()).extracting(Column::getCharacterMaximumLength).containsExactly(127, 32767, 4194303, 2147483647, -1, 65535, 65535, 127, 2147483647);
    }

    @Test
    void storageAttributesOfAColumnAreReadPast() throws IOException
    {
        write("s.t.sql", """
            CREATE TABLE `t` (
              `a` int /*!50606 STORAGE DISK */ /*!50606 COLUMN_FORMAT FIXED */ NOT NULL DEFAULT '1' COMMENT 'COLUMN_FORMAT',
              `b` point NOT NULL /*!80003 SRID 4326 */ /*!50606 COLUMN_FORMAT DYNAMIC */ /*!50606 STORAGE MEMORY */,
              `c` int DEFAULT NULL COMMENT 'x' /*!80021 ENGINE_ATTRIBUTE '{"a": 1}' */ /*!80021 SECONDARY_ENGINE_ATTRIBUTE '{"a": "it''s"}' */,
              `d` int NOT SECONDARY NOT NULL AUTO_INCREMENT,
              `e` int GENERATED ALWAYS AS ((`a` + 1)) VIRTUAL NOT SECONDARY
            ) ENGINE=InnoDB;
            """);

        InformationSchema info = read();

        assertThat(info.getColumns()).extracting(Column::getColumnName).containsExactly("a", "b", "c", "d", "e");
        assertThat(column(info, "a").getColumnDefault()).isEqualTo("1");
        assertThat(column(info, "a").getComment()).isEqualTo("COLUMN_FORMAT");
        assertThat(column(info, "c").getComment()).isEqualTo("x");
        // MySQLDatabase reads the column's EXTRA, where MySQL adds NOT SECONDARY, as neither of them.
        assertThat(column(info, "d").isIsIdentity()).isNull();
        assertThat(column(info, "e").isIsGenerated()).isNull();
    }

    @Test
    void commentsAreReadAsInformationSchemaReportsThemAndEmptyWhereThereIsNone() throws IOException
    {
        write("s.t.sql", """
            CREATE TABLE `t` (
              `id` int NOT NULL COMMENT 'the key',
              `note` varchar(20) DEFAULT NULL COMMENT 'it''s free; text',
              `plain` int DEFAULT NULL,
              PRIMARY KEY (`id`),
              KEY `ix_note` (`note`(5)) COMMENT 'by prefix',
              KEY `ix_plain` (`plain`)
            ) ENGINE=InnoDB COMMENT='one row per thing';
            """);

        InformationSchema info = read();

        assertThat(info.getSchemata()).singleElement().satisfies(schema -> assertThat(schema.getComment()).isEmpty());
        assertThat(info.getTables()).singleElement().satisfies(table -> assertThat(table.getComment()).isEqualTo("one row per thing"));
        assertThat(info.getColumns()).extracting(Column::getComment).containsExactly("the key", "it's free; text", "");
        // MySQLDatabase reads no index comment.
        assertThat(info.getIndexes()).extracting(i -> i.getIndexName() + "=" + i.getComment()).containsExactly("ix_note=", "ix_plain=");
        assertThat(info.getTableConstraints()).singleElement().satisfies(constraint -> assertThat(constraint.getComment()).isEmpty());
    }

    @Test
    void aVersionCommentInQuotedTextIsText() throws IOException
    {
        write("s.t.sql", """
            CREATE TABLE `t` (
              `a /*!80000 x */` int DEFAULT NULL COMMENT 'a /*!80023 INVISIBLE */ b',
              `b` varchar(50) DEFAULT '\\'/*!80000 x */' /*!80023 INVISIBLE */ COMMENT 'it''s /*!80000 x */',
              `c` enum('/*!80000 x */') DEFAULT NULL,
              KEY `i` (`b`) /*!80000 INVISIBLE */
            ) ENGINE=InnoDB;
            """);

        InformationSchema info = read();

        assertThat(info.getColumns()).extracting(Column::getColumnName).containsExactly("a /*!80000 x */", "b", "c");
        assertThat(info.getColumns()).extracting(Column::getComment).containsExactly("a /*!80023 INVISIBLE */ b", "it's /*!80000 x */", "");
        assertThat(column(info, "b").getColumnDefault()).isEqualTo("'/*!80000 x */");
        assertThat(column(info, "c").getDataType()).isEqualTo("enum('/*!80000 x */')");
        assertThat(info.getIndexes()).hasSize(1);
    }

    @Test
    void commentsKeepTheirLeadingAndTrailingSpacesInTablesInheritedViewColumnsAndHeaders() throws IOException
    {
        // MySQLDatabase reads the comments verbatim and the generated Java keeps the spaces; only reading jOOQ's XML back trims them.
        write("s.t.sql", """
            CREATE TABLE `t` (
              `id` int NOT NULL COMMENT 'x ',
              `note` varchar(20) DEFAULT NULL COMMENT ' y',
              PRIMARY KEY (`id`)
            ) ENGINE=InnoDB COMMENT=' z ';
            """);
        write("s.v.sql", """
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `v` AS select `s`.`t`.`id` AS `id`,`s`.`t`.`note` AS `note` from `s`.`t`;
            """);
        write("s.w.sql", """
            -- @column `id` int NOT NULL DEFAULT '0' COMMENT 'x '
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `w` AS select `s`.`t`.`id` AS `id` from `s`.`t`;
            """);

        InformationSchema info = read();

        assertThat(info.getTables()).extracting(t -> t.getTableName() + "=[" + t.getComment() + "]").containsExactlyInAnyOrder("t=[ z ]", "v=[]", "w=[]");
        assertThat(info.getColumns()).extracting(c -> c.getTableName() + "." + c.getColumnName() + "=[" + c.getComment() + "]")
            .containsExactlyInAnyOrder("t.id=[x ]", "t.note=[ y]", "v.id=[x ]", "v.note=[ y]", "w.id=[x ]");
    }

    @Test
    void enumColumnsCarryTheirLiteralsAndTheUserTypeMySqlDatabaseGivesThem() throws IOException
    {
        write("s.t.sql", """
            CREATE TABLE `t` (
              `state` enum('NEW','IN_PROGRESS','it''s') NOT NULL DEFAULT 'NEW'
            ) ENGINE=InnoDB;
            """);

        Column state = column(read(), "state");

        assertThat(state.getDataType()).isEqualTo("enum('NEW','IN_PROGRESS','it''s')");
        assertThat(state.getCharacterMaximumLength()).isEqualTo(11);
        assertThat(state.getUdtSchema()).isEqualTo("s");
        assertThat(state.getUdtName()).isEqualTo("t_state");
    }

    @Test
    void primaryAndUniqueKeysAreNamedAfterTheTableAndSortedCaseInsensitively() throws IOException
    {
        write("s.t.sql", """
            CREATE TABLE `t` (
              `id` int NOT NULL,
              `code` varchar(10) NOT NULL,
              `other` varchar(10) NOT NULL,
              PRIMARY KEY (`id`),
              UNIQUE KEY `ux_code` (`code`,`other`),
              UNIQUE KEY `UX_A` (`other`),
              UNIQUE KEY `ux_functional` ((lower(`code`)))
            ) ENGINE=InnoDB;
            """);

        InformationSchema info = read();

        assertThat(info.getTableConstraints()).extracting(TableConstraint::getConstraintName, TableConstraint::getConstraintType).containsExactly(
            tuple("KEY_t_PRIMARY", TableConstraintType.PRIMARY_KEY),
            tuple("KEY_t_UX_A", TableConstraintType.UNIQUE),
            tuple("KEY_t_ux_code", TableConstraintType.UNIQUE));
        assertThat(info.getKeyColumnUsages().stream().filter(k -> k.getConstraintName().equals("KEY_t_ux_code")))
            .extracting(k -> k.getColumnName() + "@" + k.getOrdinalPosition())
            .containsExactly("code@1", "other@2");
        // A unique key is no index for jOOQ.
        assertThat(info.getIndexes()).isEmpty();
    }

    @Test
    void foreignKeysResolveTheReferencedKeyInAnotherFile() throws IOException
    {
        write("s.parent.sql", """
            CREATE TABLE `parent` (
              `id` int NOT NULL,
              `code` varchar(10) NOT NULL,
              PRIMARY KEY (`id`),
              UNIQUE KEY `ux_code` (`code`)
            ) ENGINE=InnoDB;
            """);
        write("other.remote.sql", """
            CREATE TABLE `remote` (
              `id` int NOT NULL,
              PRIMARY KEY (`id`)
            ) ENGINE=InnoDB;
            """);
        write("s.child.sql", """
            CREATE TABLE `child` (
              `id` int NOT NULL,
              `parent_id` int NOT NULL,
              `parent_code` varchar(10) NOT NULL,
              `remote_id` int NOT NULL,
              `missing_id` int NOT NULL,
              PRIMARY KEY (`id`),
              KEY `fk_child_parent` (`parent_id`),
              KEY `fk_child_code` (`parent_code`),
              KEY `fk_child_remote` (`remote_id`),
              KEY `fk_child_missing` (`missing_id`),
              CONSTRAINT `fk_child_parent` FOREIGN KEY (`parent_id`) REFERENCES `parent` (`id`) ON DELETE CASCADE,
              CONSTRAINT `fk_child_code` FOREIGN KEY (`parent_code`) REFERENCES `parent` (`code`) ON DELETE SET NULL ON UPDATE NO ACTION,
              CONSTRAINT `fk_child_remote` FOREIGN KEY (`remote_id`) REFERENCES `other`.`remote` (`id`),
              CONSTRAINT `fk_child_missing` FOREIGN KEY (`missing_id`) REFERENCES `nowhere` (`id`)
            ) ENGINE=InnoDB;
            """);

        SnapshotReadResult result = MySqlDdlReader.read(dir);
        InformationSchema info = result.informationSchema();

        assertThat(info.getReferentialConstraints())
            .extracting(ReferentialConstraint::getConstraintName, ReferentialConstraint::getUniqueConstraintSchema, ReferentialConstraint::getUniqueConstraintName,
                ReferentialConstraint::getDeleteRule, ReferentialConstraint::getUpdateRule)
            .containsExactly(
                tuple("fk_child_code", "s", "KEY_parent_ux_code", ForeignKeyRule.SET_NULL, ForeignKeyRule.NO_ACTION),
                tuple("fk_child_parent", "s", "KEY_parent_PRIMARY", ForeignKeyRule.CASCADE, ForeignKeyRule.NO_ACTION),
                tuple("fk_child_remote", "other", "KEY_remote_PRIMARY", ForeignKeyRule.NO_ACTION, ForeignKeyRule.NO_ACTION));
        assertThat(result.warnings()).singleElement().asString().contains("fk_child_missing", "s.nowhere");
        // The index behind each foreign key is named like the constraint, and MySQLDatabase does not report it, also for the one left out.
        assertThat(info.getIndexes()).isEmpty();
    }

    @Test
    void indexesAreSortedAndSkipFunctionalKeyParts() throws IOException
    {
        write("s.t.sql", """
            CREATE TABLE `t` (
              `id` int NOT NULL,
              `a` varchar(100) NOT NULL,
              `b` int NOT NULL,
              `body` text NOT NULL,
              `amount` int NOT NULL,
              PRIMARY KEY (`id`),
              KEY `ix_b_desc` (`b` DESC,`a`(24)),
              KEY `IX_A` (`a`) /*!80000 INVISIBLE */,
              KEY `ix_functional` ((abs(`b`))),
              FULLTEXT KEY `ft_body` (`body`),
              CONSTRAINT `t_amount_chk` CHECK ((`amount` >= 0))
            ) ENGINE=InnoDB;
            """);

        InformationSchema info = read();

        assertThat(info.getIndexes()).extracting(i -> i.getIndexName()).containsExactly("ft_body", "IX_A", "ix_b_desc");
        assertThat(info.getIndexColumnUsages().stream().filter(u -> u.getIndexName().equals("ix_b_desc")))
            .extracting(u -> u.getColumnName() + "@" + u.getOrdinalPosition() + (u.isIsDescending() ? " desc" : ""))
            .containsExactly("b@1 desc", "a@2");
        assertThat(info.getCheckConstraints()).singleElement().satisfies(check -> {
            assertThat(check.getConstraintName()).isEqualTo("t_amount_chk");
            assertThat(check.getCheckClause()).isEqualTo("(`amount` >= 0)");
        });
    }

    @Test
    void aViewWithAHeaderTakesItsColumnTypesFromTheHeader() throws IOException
    {
        write("s.v.sql", """
            -- @column `id` bigint unsigned NOT NULL DEFAULT '0'
            -- @column `date` datetime DEFAULT NULL
            -- @column `amount` decimal(15,5) DEFAULT NULL
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `v` AS select `r`.`id` AS `id`,cast(`r`.`day` as datetime) AS `date`,cast(`r`.`value` as decimal(15,5)) AS `amount` from `s`.`measurements` `r` where (`r`.`batch` = (select max(`x`.`batch`) from `s`.`measurements` `x`));
            """);

        InformationSchema info = read();

        assertThat(info.getTables()).singleElement().satisfies(t -> assertThat(t.getTableType()).isEqualTo(TableType.VIEW));
        assertThat(info.getViews()).singleElement().satisfies(v -> assertThat(v.getViewDefinition()).startsWith("create view `v` as select `r`.`id` AS `id`,"));
        assertColumn(info, "id", "bigintunsigned", 0, 20, 0);
        assertThat(column(info, "id").getColumnDefault()).isEqualTo("0");
        assertThat(column(info, "id").isIsNullable()).isFalse();
        assertColumn(info, "date", "datetime", 0, 0, 0);
        assertThat(column(info, "date").isIsNullable()).isTrue();
        assertColumn(info, "amount", "decimal", 0, 15, 5);
    }

    @Test
    void ordinaryCommentsAroundAHeaderAreNoColumns() throws IOException
    {
        write("s.v.sql", """
            -- the newest batch of measurements
            -- @columns are declared below
            --@column `ignored` int NOT NULL
            -- @column `id` bigint unsigned NOT NULL DEFAULT '0'
            -- @column `date` datetime DEFAULT NULL
            -- maintained by hand
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `v` AS select `r`.`id` AS `id`,cast(`r`.`day` as datetime) AS `date` from `s`.`measurements` `r`;
            """);

        InformationSchema info = read();

        assertThat(info.getColumns()).extracting(Column::getColumnName).containsExactly("id", "date");
        assertColumn(info, "id", "bigintunsigned", 0, 20, 0);
        assertColumn(info, "date", "datetime", 0, 0, 0);
    }

    @Test
    void aHeaderThatDoesNotMatchTheSelectFails() throws IOException
    {
        write("s.v.sql", """
            -- @column `id` bigint unsigned NOT NULL
            -- @column `renamed` datetime DEFAULT NULL
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `v` AS select `r`.`id` AS `id`,cast(`r`.`day` as datetime) AS `date` from `s`.`measurements` `r`;
            """);

        assertThatThrownBy(this::read).isInstanceOf(MySqlDdlException.class)
            .hasMessageContaining("s.v.sql")
            .hasMessageContaining("[id, renamed]")
            .hasMessageContaining("[id, date]");
    }

    @Test
    void aPlainProjectionWithoutHeaderTakesTheColumnsOfItsTable() throws IOException
    {
        write("s.t.sql", """
            CREATE TABLE `t` (
              `id` bigint unsigned NOT NULL AUTO_INCREMENT,
              `flag` tinyint(1) NOT NULL DEFAULT '1',
              PRIMARY KEY (`id`)
            ) ENGINE=InnoDB;
            """);
        write("legacy.t.sql", """
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `t` AS select `s`.`t`.`id` AS `id`,`s`.`t`.`flag` AS `enabled` from `s`.`t`;
            """);

        InformationSchema info = read();

        List<Column> view = info.getColumns().stream().filter(c -> c.getTableSchema().equals("legacy")).toList();
        assertThat(view).extracting(Column::getColumnName, Column::getDataType, Column::getColumnDefault).containsExactly(
            // A view column over an AUTO_INCREMENT column reports DEFAULT 0, and is no identity.
            tuple("id", "bigintunsigned", "0"),
            tuple("enabled", "tinyint(1)", "1"));
        assertThat(view.getFirst().isIsIdentity()).isNull();
        assertThat(info.getTableConstraints()).extracting(TableConstraint::getTableSchema).containsOnly("s");
    }

    @Test
    void anInvisibleAutoIncrementColumnIsNoIdentity() throws IOException
    {
        // The column MySQL generates for a table without a primary key, and an index whose INVISIBLE says nothing about its column.
        write("s.t.sql", """
            CREATE TABLE `t` (
              `my_row_id` bigint unsigned NOT NULL AUTO_INCREMENT /*!80023 INVISIBLE */,
              `name` varchar(50) NOT NULL,
              PRIMARY KEY (`my_row_id`)
            ) ENGINE=InnoDB;
            """);
        write("s.u.sql", """
            CREATE TABLE `u` (
              `id` bigint unsigned NOT NULL AUTO_INCREMENT,
              PRIMARY KEY (`id`),
              UNIQUE KEY `u_id` (`id`) /*!80000 INVISIBLE */
            ) ENGINE=InnoDB;
            """);

        InformationSchema info = read();

        assertThat(info.getColumns()).extracting(Column::getColumnName, Column::isIsIdentity).containsExactlyInAnyOrder(
            tuple("my_row_id", null), tuple("name", null), tuple("id", true));
    }

    @Test
    void theColumnListOfAViewNamesItsColumns() throws IOException
    {
        write("s.t.sql", """
            CREATE TABLE `t` (
              `id` bigint unsigned NOT NULL,
              `name` varchar(50) NOT NULL
            ) ENGINE=InnoDB;
            """);
        write("s.plain.sql", """
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `s`.`plain` (`x`,`y`) AS select `s`.`t`.`name` AS `name`,`s`.`t`.`id` AS `id` from `s`.`t`;
            """);
        write("s.counted.sql", """
            -- @column `n` bigint NOT NULL DEFAULT '0'
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `s`.`counted` (`n`) AS select count(0) AS `count(0)` from `s`.`t`;
            """);

        InformationSchema info = read();

        assertThat(info.getColumns()).filteredOn(c -> !c.getTableName().equals("t")).extracting(Column::getTableName, Column::getColumnName, Column::getDataType).containsExactly(
            tuple("counted", "n", "bigint"), tuple("plain", "x", "varchar"), tuple("plain", "y", "bigintunsigned"));
        // information_schema.VIEWS, where jOOQ reads the definition, has no column list.
        assertThat(info.getViews()).extracting(View::getViewDefinition).contains("create view `counted` as select count(0) AS `count(0)` from `s`.`t`");
    }

    @Test
    void aHeaderThatDoesNotMatchTheColumnListFails() throws IOException
    {
        write("s.v.sql", """
            -- @column `count(0)` bigint NOT NULL DEFAULT '0'
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `s`.`v` (`n`) AS select count(0) AS `count(0)` from `s`.`t`;
            """);

        assertThatThrownBy(this::read).isInstanceOf(MySqlDdlException.class).hasMessageContaining("[count(0)]").hasMessageContaining("[n]");
    }

    @Test
    void anInvisibleGeneratedColumnIsNoGeneratedColumn() throws IOException
    {
        write("s.t.sql", """
            CREATE TABLE `t` (
              `a` int NOT NULL,
              `hidden` int GENERATED ALWAYS AS ((`a` * 2)) STORED /*!80023 INVISIBLE */,
              `shown` int GENERATED ALWAYS AS ((`a` * 2)) STORED
            ) ENGINE=InnoDB;
            """);

        InformationSchema info = read();

        assertThat(column(info, "hidden").isIsGenerated()).isNull();
        assertThat(column(info, "hidden").getGenerationExpression()).isNull();
        assertThat(column(info, "hidden").getGenerationOption()).isNull();
        assertThat(column(info, "shown").isIsGenerated()).isTrue();
    }

    @Test
    void aPlainProjectionOverAGeneratedColumnIsNoGeneratedColumn() throws IOException
    {
        write("s.t.sql", """
            CREATE TABLE `t` (
              `a` int NOT NULL,
              `doubled` int GENERATED ALWAYS AS ((`a` * 2)) STORED
            ) ENGINE=InnoDB;
            """);
        write("s.v.sql", """
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `v` AS select `s`.`t`.`doubled` AS `doubled` from `s`.`t`;
            """);

        Column view = read().getColumns().stream().filter(c -> c.getTableName().equals("v")).findFirst().orElseThrow();

        assertThat(view.isIsGenerated()).isNull();
        assertThat(view.getGenerationExpression()).isNull();
        assertThat(view.getGenerationOption()).isNull();
        assertThat(view.getDataType()).isEqualTo("int");
    }

    @Test
    void theTableCommentIsTheCommentOptionNotTextInsideAnotherOption()
    {
        assertThat(MySqlDdlReader.tableComment(") ENGINE=InnoDB CONNECTION='mysql://host/db COMMENT=fake' COMMENT='the real one'")).isEqualTo("the real one");
        assertThat(MySqlDdlReader.tableComment(") ENGINE=InnoDB CONNECTION='COMMENT=fake'")).isEmpty();
    }

    @Test
    void aComputedViewWithoutHeaderFailsNamingTheHeaderToAdd() throws IOException
    {
        write("s.v.sql", """
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `v` AS select `r`.`id` AS `id`,cast(`r`.`day` as datetime) AS `date` from `s`.`measurements` `r`;
            """);

        assertThatThrownBy(this::read).isInstanceOf(MySqlDdlException.class)
            .hasMessageContaining("s.v.sql")
            .hasMessageContaining(ViewColumnHeader.MARKER)
            .hasMessageContaining("TABLE_SCHEMA = 's' AND TABLE_NAME = 'v'");
    }

    @Test
    void aPartialReadReportsEveryViewItCannotTypeAndNothingElseOfWhatItFailsOn() throws IOException
    {
        write("schema.sql", """
            CREATE VIEW `s`.`a` AS select `s`.`z`.`n` AS `n` from `s`.`z`;

            -- @column `n` int NOT NULL
            CREATE VIEW `s`.`b` AS select `s`.`z`.`n` AS `n` from `s`.`z`;

            CREATE VIEW `s`.`c` AS select `s`.`t`.`n` AS `n` from `s`.`t`;

            CREATE VIEW `s`.`z` AS select 1 AS `n`;
            """);

        PartialSnapshotReadResult read = MySqlDdlReader.readPartially(List.of(dir), null);

        assertThat(read.untypedViews()).containsExactly(
            new UntypedView("s", "a", "schema.sql:1", "its source s.z is a view"),
            new UntypedView("s", "c", "schema.sql:6", "its source table s.t is not among the files"),
            new UntypedView("s", "z", "schema.sql:8", "it is not a plain projection of one table"));
        InformationSchema info = read.result().informationSchema();
        assertThat(info.getTables()).extracting(t -> t.getTableName()).containsExactly("a", "b", "c", "z");
        assertThat(info.getColumns()).extracting(Column::getTableName).containsExactly("b");
        assertThatThrownBy(this::read).isInstanceOf(MySqlDdlException.class).hasMessageStartingWith("schema.sql:1: the column types of view s.a cannot be inferred, its source s.z is a view. Add one line");

        write("broken.sql", "CREATE TABLE `s`.`t` (\n  `m` int NOT NULL\n) ENGINE=InnoDB;\n");
        assertThatThrownBy(() -> MySqlDdlReader.readPartially(List.of(dir), null)).isInstanceOf(MySqlDdlException.class).hasMessageContaining("schema.sql:6: the view selects n, which s.t does not define");
    }

    @Test
    void aHeaderLineReadsBackToTheValuesItWasWrittenFrom() throws IOException
    {
        String trickyDefault = "it's a \\ path\nwith a newline";
        write("s.v.sql", String.join("\n",
            MySqlViewColumnHeader.line("we`ird", "enum('A','B')", false, trickyDefault),
            MySqlViewColumnHeader.line("n", "int unsigned", true, null, "a note, it's \\ here"),
            "CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `v` AS select 'A' AS `we``ird`,NULL AS `n`;",
            ""));

        InformationSchema info = read();

        assertThat(column(info, "we`ird").getColumnDefault()).isEqualTo(trickyDefault);
        assertThat(column(info, "we`ird").getDataType()).isEqualTo("enum('A','B')");
        assertThat(column(info, "we`ird").isIsNullable()).isFalse();
        assertThat(column(info, "n").getColumnDefault()).isNull();
        assertThat(column(info, "n").getDataType()).isEqualTo("intunsigned");
        assertThat(column(info, "n").getComment()).isEqualTo("a note, it's \\ here");
        assertThat(column(info, "we`ird").getComment()).isEmpty();
    }

    @Test
    void anUnknownConstructFailsNamingTheFileAndLine() throws IOException
    {
        write("s.t.sql", """
            CREATE TABLE `t` (
              `id` int NOT NULL,
              `tags` hyper('a','b') NOT NULL
            ) ENGINE=InnoDB;
            """);
        write("s.u.sql", """
            CREATE TABLE `u` (
              `id` int NOT NULL,
              `x` int NOT NULL SOMETHING_NEW
            ) ENGINE=InnoDB;
            """);

        assertThatThrownBy(() -> MySqlDdlReader.read(List.of(dir.resolve("s.t.sql")))).isInstanceOf(MySqlDdlException.class)
            .hasMessageContaining("s.t.sql").hasMessageContaining("hyper");
        assertThatThrownBy(() -> MySqlDdlReader.read(List.of(dir.resolve("s.u.sql")))).isInstanceOf(MySqlDdlException.class)
            .hasMessageStartingWith("s.u.sql:3: ").hasMessageContaining("SOMETHING_NEW");
    }

    @Test
    void anObjectNeedsASchemaFromItsNameAUseOrTheFileName() throws IOException
    {
        write("schema.sql", "CREATE TABLE `t` (\n  `id` int NOT NULL\n) ENGINE=InnoDB;\n");

        assertThatThrownBy(() -> MySqlDdlReader.read(dir.resolve("schema.sql"))).isInstanceOf(MySqlDdlException.class)
            .hasMessageStartingWith("schema.sql:1: no schema for t");
    }

    @Test
    void oneFileHoldsManyStatementsAcrossSchemas() throws IOException
    {
        write("schema.sql", """
            CREATE TABLE `a`.`parent` (
              `id` int NOT NULL,
              PRIMARY KEY (`id`)
            ) ENGINE=InnoDB;

            -- any comment
            USE `b`;

            CREATE TABLE `child` (
              `id` int NOT NULL,
              `parent_id` int NOT NULL,
              PRIMARY KEY (`id`),
              KEY `fk_child_parent` (`parent_id`),
              CONSTRAINT `fk_child_parent` FOREIGN KEY (`parent_id`) REFERENCES `a`.`parent` (`id`)
            ) ENGINE=InnoDB;

            -- @column `id` int NOT NULL
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `a`.`v` AS select `p`.`id` AS `id` from `a`.`parent` `p`;
            """);

        SnapshotReadResult result = MySqlDdlReader.read(dir.resolve("schema.sql"));

        assertThat(result.informationSchema().getTables()).extracting(t -> t.getTableSchema() + "." + t.getTableName() + " " + t.getTableType())
            .containsExactly("a.parent BASE TABLE", "b.child BASE TABLE", "a.v VIEW");
        assertThat(result.informationSchema().getReferentialConstraints()).singleElement()
            .satisfies(fk -> assertThat(fk.getUniqueConstraintSchema() + "." + fk.getUniqueConstraintName()).isEqualTo("a.KEY_parent_PRIMARY"));
        assertThat(result.informationSchema().getViews()).singleElement()
            .satisfies(v -> assertThat(v.getViewDefinition()).isEqualTo("create view `v` as select `p`.`id` AS `id` from `a`.`parent` `p`"));
        assertThat(result.warnings()).isEmpty();
    }

    @Test
    void manyFilesAndDirectoriesAreReadAsOneSchema() throws IOException
    {
        Path more = Files.createDirectories(dir.resolve("more"));
        write("tables.sql", """
            CREATE TABLE `s`.`parent` (
              `id` int NOT NULL,
              PRIMARY KEY (`id`)
            ) ENGINE=InnoDB;
            CREATE TABLE `s`.`other` (
              `id` int NOT NULL
            ) ENGINE=InnoDB;
            """);
        Files.writeString(more.resolve("s.child.sql"), """
            CREATE TABLE `child` (
              `parent_id` int NOT NULL,
              KEY `fk_child_parent` (`parent_id`),
              CONSTRAINT `fk_child_parent` FOREIGN KEY (`parent_id`) REFERENCES `parent` (`id`)
            ) ENGINE=InnoDB
            """);

        InformationSchema info = MySqlDdlReader.read(List.of(dir.resolve("tables.sql"), more)).informationSchema();

        assertThat(info.getTables()).extracting(t -> t.getTableName()).containsExactly("child", "parent", "other");
        assertThat(info.getReferentialConstraints()).extracting(ReferentialConstraint::getUniqueConstraintName).containsExactly("KEY_parent_PRIMARY");
    }

    @Test
    void crlfLineEndsReadLikeLf() throws IOException
    {
        write("schema.sql", """
            -- @column `id` int NOT NULL
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `s`.`v` AS select `t`.`id` AS `id` from `s`.`t`;

            CREATE TABLE `s`.`t` (
              `id` int NOT NULL,
              PRIMARY KEY (`id`)
            ) ENGINE=InnoDB;
            """.replace("\n", "\r\n"));

        InformationSchema info = read();

        assertThat(info.getTables()).extracting(t -> t.getTableName()).containsExactly("v", "t");
        assertThat(info.getColumns()).extracting(Column::getColumnName).containsExactly("id", "id");
        assertThat(info.getViews()).singleElement().satisfies(v -> assertThat(v.getViewDefinition()).doesNotContain("\r"));
    }

    @Test
    void anObjectDefinedTwiceFails() throws IOException
    {
        write("one.sql", "CREATE TABLE `s`.`t` (\n  `id` int NOT NULL\n) ENGINE=InnoDB;\n");
        write("two.sql", "USE `s`;\n\nCREATE TABLE `t` (\n  `id` int NOT NULL\n) ENGINE=InnoDB;\n");

        assertThatThrownBy(this::read).isInstanceOf(MySqlDdlException.class).hasMessageContaining("s.t is defined twice: one.sql:1 and two.sql:3");
    }

    @Test
    void statementsSplitAFileWithTheirCommentLines()
    {
        List<SnapshotStatement> statements = MySqlDdlReader.statements("schema.sql", """
            CREATE TABLE `s`.`t` (
              `id` int NOT NULL COMMENT 'ends with;'
            ) ENGINE=InnoDB;

            -- @column `id` int NOT NULL
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `s`.`v` AS select `t`.`id` AS `id` from `s`.`t`;
            """);

        assertThat(statements).extracting(SnapshotStatement::qualifiedName, SnapshotStatement::line).containsExactly(tuple("s.t", 1), tuple("s.v", 5));
        assertThat(statements.get(1).text()).startsWith("-- @column `id` int NOT NULL\nCREATE ALGORITHM").endsWith("`s`.`t`;");
    }

    @Test
    void theDefinitionOfAViewThatStartsWithAParenthesisIsInUpperCase() throws IOException
    {
        write("s.v.sql", """
            -- @column `x` bigint NOT NULL
            CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `s`.`v` (`x`) AS (select 1 AS `1` limit 1) union select 2 AS `2`;
            """);

        assertThat(read().getViews()).extracting(View::getViewDefinition).containsExactly("CREATE VIEW `v` AS (select 1 AS `1` limit 1) union select 2 AS `2`");
    }

    @Test
    void onlyASelectOfTheColumnsOfOneTableIsAPlainProjection()
    {
        assertThat(MySqlDdlReader.plainProjection("select `s`.`t`.`id` AS `id`,`s`.`t`.`a``b` AS `c``d, ` from `s`.`t`")).satisfies(projection -> {
            assertThat(projection.source()).isEqualTo(new MySqlDdlReader.SchemaObject("s", "t"));
            assertThat(projection.columns()).containsExactly(new String[] {"id", "id"}, new String[] {"a`b", "c`d, "});
        });
        assertThat(MySqlDdlReader.plainProjection("select distinct `s`.`t`.`id` AS `id` from `s`.`t`")).isNotNull();
        for (String select : List.of(
            "select `s`.`t`.`id` AS `id` from `s`.`t` union select count(0) AS `count(0)` from `s`.`u`",
            "select `s`.`t`.`id` AS `id` from `s`.`t` union select `s`.`u`.`id` AS `id` from `s`.`u`",
            "select (select `s`.`u`.`id` AS `id` from `s`.`u` limit 1) AS `s`,`s`.`t`.`id` AS `id` from `s`.`t`",
            "select (select `s`.`u`.`x` AS `x` from `s`.`u`) AS `s` from `s`.`t`",
            "select `s`.`t`.`id` AS `id` from `s`.`t` where (`s`.`t`.`id` in (select `s`.`u`.`id` from `s`.`u`",
            "select (`s`.`t`.`id` + `s`.`t`.`n`) AS `id` from `s`.`t`",
            "select `s`.`u`.`id` AS `id` from `s`.`t`",
            "select `o`.`id` AS `id` from `s`.`t` `o`",
            "select `s`.`t`.`id` AS `id` from `s`.`t` limit 3",
            "select -`s`.`t`.`id` AS `id` from `s`.`t`",
            "with `x` as (select 1 AS `1`) select `s`.`t`.`id` AS `id` from `s`.`t`",
            "(select `s`.`t`.`id` AS `id` from `s`.`t`)")) {
            assertThat(MySqlDdlReader.plainProjection(select)).as(select).isNull();
        }
    }

    @Test
    void selectAliasesAreTheOnesOfTheFirstSelect()
    {
        assertThat(MySqlDdlReader.selectAliases("with `x` as (select `a` AS `no` from `t` where (`b` = ')')), `y` (`q`) as (select 1 AS `1`) select `x`.`a` AS `a`,`y`.`q` AS `q` from (`x` join `y`)"))
            .containsExactly("a", "q");
        assertThat(MySqlDdlReader.selectAliases("with recursive `r` (`n`) as (select 1 AS `1` union all select (`r`.`n` + 1) AS `n+1` from `r`) select `r`.`n` AS `n` from `r`")).containsExactly("n");
        assertThat(MySqlDdlReader.selectAliases("(select `t`.`a` AS `a`,(select 1 from `u`) AS `s` from `t` limit 1) union all select 3 AS `3`,4 AS `4` order by `a`")).containsExactly("a", "s");
        assertThat(MySqlDdlReader.selectAliases("((select `t`.`a` AS `a` from `t` limit 1) union (select 3 AS `3`))")).containsExactly("a");
        assertThat(MySqlDdlReader.selectAliases("select 1 AS `one`,'from' AS `text` union select 2 AS `2`,'x' AS `x`")).containsExactly("one", "text");
        assertThat(MySqlDdlReader.selectAliases("select 1 AS `one` limit 1")).containsExactly("one");
        assertThat(MySqlDdlReader.selectAliases("select NULL AS `one` from DUAL  where false")).containsExactly("one");
        assertThat(MySqlDdlReader.selectAliases("values row(1,concat('a,',2)),row(3,4)")).containsExactly("column_0", "column_1");
        assertThat(MySqlDdlReader.selectAliases("(values row(1) limit 1) union select 2 AS `2`")).containsExactly("column_0");
        assertThat(MySqlDdlReader.selectAliases("values 1")).isNull();
        assertThat(MySqlDdlReader.selectAliases("with `x` as select 1")).isNull();
    }

    @Test
    void selectAliasesAreTheTopLevelOnes()
    {
        assertThat(MySqlDdlReader.selectAliases("select `a`.`b` AS `x`,cast(`c` as decimal(10,2)) AS `y`,(select 1 AS `z` from `t`) AS `w` from `t` where `a` = ','"))
            .containsExactly("x", "y", "w");
        assertThat(MySqlDdlReader.selectAliases("select `a` from `t`")).isNull();
    }

    private void write(String name, String content) throws IOException
    {
        Files.writeString(dir.resolve(name), content);
    }

    private InformationSchema read() throws IOException
    {
        return MySqlDdlReader.read(dir).informationSchema();
    }

    private static Column column(InformationSchema info, String name)
    {
        return info.getColumns().stream().filter(c -> c.getColumnName().equals(name)).findFirst().orElseThrow();
    }

    private static void assertColumn(InformationSchema info, String name, String dataType, int length, int precision, int scale)
    {
        Column column = column(info, name);
        assertThat(column.getDataType()).as(name).isEqualTo(dataType);
        assertThat(column.getCharacterMaximumLength()).as(name).isEqualTo(length);
        assertThat(column.getNumericPrecision()).as(name).isEqualTo(precision);
        assertThat(column.getNumericScale()).as(name).isEqualTo(scale);
    }
}
