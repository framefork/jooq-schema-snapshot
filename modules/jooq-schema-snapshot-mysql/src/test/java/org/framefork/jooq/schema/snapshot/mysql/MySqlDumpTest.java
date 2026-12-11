package org.framefork.jooq.schema.snapshot.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.framefork.jooq.schema.snapshot.PartialSnapshotReadResult;
import org.framefork.jooq.schema.snapshot.UntypedView;
import org.jooq.util.xml.jaxb.Column;
import org.jooq.util.xml.jaxb.InformationSchema;
import org.jooq.util.xml.jaxb.Table;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Output of {@code mysqldump --no-data}, as MySQL 8.4 and 9.7 write it. The drift suite reads what their own mysqldump prints. */
class MySqlDumpTest
{

    private static final String HEADER = """
        -- MySQL dump 10.13  Distrib 9.7.4, for Linux (x86_64)
        --
        -- Host: 127.0.0.1    Database: app
        -- ------------------------------------------------------
        -- Server version	9.7.4

        /*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
        /*!50503 SET NAMES utf8mb4 */;
        /*!40103 SET TIME_ZONE='+00:00' */;
        /*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;
        /*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
        SET @MYSQLDUMP_TEMP_LOG_BIN = @@SESSION.SQL_LOG_BIN;
        SET @@SESSION.SQL_LOG_BIN= 0;

        --
        -- GTID state at the beginning of the backup
        --

        SET @@GLOBAL.GTID_PURGED=/*!80000 '+'*/ 'c073c58e-f543-11f1-aa93-ee3ff2d66994:1-29,
        d073c58e-f543-11f1-aa93-ee3ff2d66994:1-3';

        """;

    private static final String TABLE = """
        DROP TABLE IF EXISTS `orders`;
        /*!40101 SET @saved_cs_client     = @@character_set_client */;
        /*!50503 SET character_set_client = utf8mb4 */;
        CREATE TABLE `orders` (
          `id` bigint unsigned NOT NULL AUTO_INCREMENT,
          `state` enum('NEW','SENT') NOT NULL COMMENT 'it''s; */ new;',
          PRIMARY KEY (`id`)
        ) ENGINE=InnoDB AUTO_INCREMENT=3 DEFAULT CHARSET=utf8mb4
        /*!50100 PARTITION BY HASH (`id`)
        PARTITIONS 2 */;
        /*!40101 SET character_set_client = @saved_cs_client */;

        """;

    private static final String PLACEHOLDERS = """
        DROP TABLE IF EXISTS `order_count`;
        /*!50001 DROP VIEW IF EXISTS `order_count`*/;
        SET @saved_cs_client     = @@character_set_client;
        /*!50503 SET character_set_client = utf8mb4 */;
        /*!50001 CREATE VIEW `order_count` AS SELECT\s
         1 AS `n`,
         1 AS `*/ n;`*/;
        SET character_set_client = @saved_cs_client;
        /*!50001 CREATE VIEW `sent_orders` AS SELECT\s
         1 AS `id`*/;
        /*!50001 CREATE VIEW `order_ids` AS SELECT\s
         1 AS `order_id`*/;

        """;

    private static final String VIEWS = """
        /*!50001 DROP VIEW IF EXISTS `order_count`*/;
        /*!50001 SET character_set_client      = utf8mb4 */;
        /*!50001 CREATE ALGORITHM=UNDEFINED */
        /*!50013 DEFINER=`root`@`%` SQL SECURITY DEFINER */
        /*!50001 VIEW `order_count` AS select count(0) AS `n`,'*/ ''\\' */' AS `*/ n;` from `orders` */;
        /*!50001 CREATE ALGORITHM=UNDEFINED */
        /*!50013 DEFINER=`root`@`%` SQL SECURITY INVOKER */
        /*!50001 VIEW `sent_orders` AS select `orders`.`id` AS `id` from `orders` where (`orders`.`state` = 'SENT') */
        /*!50002 WITH CASCADED CHECK OPTION */;
        /*!50001 CREATE ALGORITHM=UNDEFINED */
        /*!50013 SQL SECURITY DEFINER */
        /*!50001 VIEW `order_ids` (`order_id`) AS select `orders`.`id` AS `id` from `orders` */
        /*!50002 WITH LOCAL CHECK OPTION */;
        SET @@SESSION.SQL_LOG_BIN = @MYSQLDUMP_TEMP_LOG_BIN;
        /*!40101 SET SQL_MODE=@OLD_SQL_MODE */;

        -- Dump completed on 2026-12-11  9:18:03
        """;

    private static final String CODE = """
        /*!50003 SET sql_mode              = 'ONLY_FULL_GROUP_BY,STRICT_TRANS_TABLES' */ ;
        DELIMITER ;;
        /*!50003 CREATE*/ /*!50017 DEFINER=`root`@`%`*/ /*!50003 TRIGGER `orders_bi` BEFORE INSERT ON `orders` FOR EACH ROW BEGIN
        SET NEW.state = 'a;';
        CREATE TEMPORARY TABLE `x` (
          `id` int
        );
        END */;;
        DELIMITER ;
        /*!50003 SET sql_mode              = @saved_sql_mode */ ;
        /*!50032 DROP TRIGGER IF EXISTS `b` */;
        DELIMITER ;;
        /*!50003 CREATE*/ /*!50017*/ /*!50003 TRIGGER `b` BEFORE INSERT ON `orders` FOR EACH ROW SET NEW.state = 'NEW' */;;
        DELIMITER ;
        /*!50106 DROP EVENT IF EXISTS `purge` */;
        DELIMITER ;;
        /*!50003 SET time_zone             = 'SYSTEM' */ ;;
        /*!50106 CREATE*/ /*!50117 DEFINER=`root`@`%`*/ /*!50106 EVENT `purge` ON SCHEDULE EVERY 1 DAY STARTS '2026-12-11 09:18:03' ON COMPLETION NOT PRESERVE ENABLE DO SELECT 1 */ ;;
        /*!50003 SET time_zone             = @saved_time_zone */ ;;
        DELIMITER ;
        /*!50003 DROP PROCEDURE IF EXISTS `close` */;
        ALTER DATABASE `app` CHARACTER SET latin1 COLLATE latin1_swedish_ci ;
        DELIMITER ;;
        CREATE DEFINER=`ro ot`@`%` PROCEDURE `close`(IN p_id BIGINT UNSIGNED)
        BEGIN
        CREATE TABLE `decoy` (
          `id` int NOT NULL
        );
        SET @x = 'y
        DELIMITER ;
        ';
        END ;;
        DELIMITER ;
        ALTER DATABASE `app` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci ;
        DELIMITER ;;
        CREATE FUNCTION `total`() RETURNS int
        RETURN 1 ;;
        DELIMITER ;

        """;

    @TempDir
    Path dir;

    @Test
    void theTablesAndViewsAreReadAndNothingElse() throws IOException
    {
        PartialSnapshotReadResult read = read(HEADER + TABLE + PLACEHOLDERS + CODE + VIEWS, "app");

        InformationSchema info = read.result().informationSchema();
        assertThat(info.getTables()).extracting(table -> table.getTableSchema() + "." + table.getTableName() + " " + table.getTableType())
            .containsExactly("app.orders BASE TABLE", "app.order_count VIEW", "app.sent_orders VIEW", "app.order_ids VIEW");
        assertThat(info.getColumns()).extracting(column -> column.getTableName() + "." + column.getColumnName() + " " + column.getDataType())
            .containsExactly("orders.id bigintunsigned", "orders.state enum('NEW','SENT')", "order_ids.order_id bigintunsigned");
        assertThat(info.getColumns().get(1).getComment()).isEqualTo("it's; */ new;");
        assertThat(info.getRoutines()).isEmpty();
        assertThat(info.getViews()).extracting(view -> view.getViewDefinition()).containsExactly(
            "create view `order_count` as select count(0) AS `n`,'*/ ''\\' */' AS `*/ n;` from `orders`",
            "create view `sent_orders` as select `orders`.`id` AS `id` from `orders` where (`orders`.`state` = 'SENT')",
            "create view `order_ids` as select `orders`.`id` AS `id` from `orders`");
        assertThat(read.untypedViews()).extracting(UntypedView::qualifiedName).containsExactly("app.order_count", "app.sent_orders");
        assertThat(read.untypedViews().getFirst().location()).isEqualTo("dump.sql:" + (lines(HEADER + TABLE + PLACEHOLDERS + CODE) + 3));
        assertThat(read.result().warnings()).singleElement().asString().contains("dump.sql", "app.close, app.total", "exportJooqSnapshot");
    }

    @Test
    void lineEndsOfACheckoutOnWindowsAreReadToo() throws IOException
    {
        PartialSnapshotReadResult read = read((HEADER + TABLE + PLACEHOLDERS + CODE + VIEWS).replace("\n", "\r\n"), "app");

        assertThat(read.result().informationSchema().getTables()).hasSize(4);
        assertThat(read.untypedViews()).hasSize(2);
    }

    @Test
    void severalDatabasesNameTheirSchemas() throws IOException
    {
        String database = """
            /*!40000 DROP DATABASE IF EXISTS `%1$s`*/;

            CREATE DATABASE /*!32312 IF NOT EXISTS*/ `%1$s` /*!40100 DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci */ /*!80016 DEFAULT ENCRYPTION='N' */;

            USE `%1$s`;

            """;
        InformationSchema info = read(database.formatted("app") + TABLE + PLACEHOLDERS + database.formatted("reporting") + TABLE + "USE `app`;\n" + VIEWS, "unused").result().informationSchema();

        assertThat(info.getTables()).extracting(Table::getTableSchema).containsExactly("app", "reporting", "app", "app", "app");
    }

    @Test
    void theRowsThatFrameworksAddOfTheirMigrationsAreSkipped() throws IOException
    {
        InformationSchema info = read(TABLE + """
            LOCK TABLES `orders` WRITE;
            set autocommit=0;
            /*!40000 ALTER TABLE `orders` DISABLE KEYS */;
            INSERT INTO `orders` (id, `state`) VALUES (1,'a;b'),(2,'it''s \\' (');
            INSERT INTO orders VALUES
              ('1'),
              ('CREATE TABLE `x` (');
            REPLACE  INTO `orders` VALUES (1,_binary 'a;b'),(2,0xFF);
            /*!40000 ALTER TABLE `orders` ENABLE KEYS */;
            /*!50606 SET GLOBAL INNODB_STATS_AUTO_RECALC=OFF */;
            UNLOCK TABLES;
            commit;
            /*! FLUSH PRIVILEGES */;
            """, "app").result().informationSchema();

        assertThat(info.getTables()).extracting(Table::getTableName).containsExactly("orders");
    }

    @Test
    void aHeaderAboveAViewGivesItsTypes() throws IOException
    {
        PartialSnapshotReadResult read = read(TABLE + VIEWS.replace("/*!50001 CREATE ALGORITHM=UNDEFINED */\n/*!50013 DEFINER=`root`@`%` SQL SECURITY INVOKER */",
            "-- @column `id` bigint unsigned NOT NULL DEFAULT '0'\n/*!50001 CREATE ALGORITHM=UNDEFINED */\n/*!50013 DEFINER=`root`@`%` SQL SECURITY INVOKER */"), "app");

        assertThat(read.untypedViews()).extracting(UntypedView::name).containsExactly("order_count");
        assertThat(read.result().informationSchema().getColumns()).extracting(Column::getTableName).containsExactly("orders", "orders", "sent_orders", "order_ids");
    }

    @Test
    void anUnqualifiedProjectionSelectsFromTheSchemaOfTheView() throws IOException
    {
        PartialSnapshotReadResult read = read("""
            CREATE TABLE `app`.`t` (
              `n` int NOT NULL
            ) ENGINE=InnoDB;
            CREATE TABLE `other`.`t` (
              `n` datetime NOT NULL
            ) ENGINE=InnoDB;
            CREATE VIEW `app`.`a` AS select `t`.`n` AS `n` from `t`;
            CREATE VIEW `app`.`b` AS select `other`.`t`.`n` AS `n` from `other`.`t`;
            CREATE VIEW `app`.`c` AS select `t`.`n` AS `n` from `other`.`t`;
            CREATE VIEW `app`.`d` AS select `t`.`n` AS `n` from `other`.`t` `t`;
            CREATE VIEW `app`.`e` AS select `n` AS `n` from `t`;
            """, null);

        assertThat(read.result().informationSchema().getColumns()).extracting(column -> column.getTableName() + " " + column.getDataType()).containsExactly("t int", "t datetime", "a int", "b datetime");
        assertThat(read.untypedViews()).extracting(UntypedView::name).containsExactly("c", "d", "e");
    }

    @Test
    void anythingElseFails()
    {
        for (String statement : List.of(
            "ALTER TABLE `orders` ADD KEY `k` (`id`);",
            "/*!50001 ALTER TABLE `orders` ADD KEY `k` (`id`) */;",
            "CREATE INDEX `k` ON `orders` (`id`);",
            "/*!50003 CREATE TABLE `x` (\n  `id` int\n) */;",
            "/*!50001 CREATE TABLE `order_count` (\n  `n` int\n) */;",
            "DROP TABLE IF EXISTS `orders`, `x`;",
            "DROP TABLE `orders`;",
            "DROP TABLE IF EXISTS `orders`;",
            "USE `x`; CREATE TABLE `lost` (`id` int);",
            "SET @x = 1\nCREATE TABLE `lost` (\n  `id` int\n);",
            "SET @@GLOBAL.GTID_PURGED=/*!80000 '+'*/ 'c073c58e-f543-11f1-aa93-ee3ff2d66994:1-29'\nCREATE TABLE `lost` (\n  `id` int\n);",
            "SET @@GLOBAL.GTID_PURGED='c073c58e-f543-11f1-aa93-ee3ff2d66994:1-29', @x = 1\nCREATE TABLE `lost` (\n  `id` int\n);",
            "SET @x = 1; CREATE TABLE `lost` (`id` int);",
            "/*!40101 SET @x = 1 */ CREATE TABLE `lost` (`id` int);",
            "DROP TABLE IF EXISTS `x`; CREATE TABLE `lost` (`id` int);",
            "INSERT INTO `orders` SELECT * FROM `x`;",
            "INSERT INTO `orders` VALUES (1); CREATE TABLE `lost` (`id` int);",
            "CREATE DATABASE `x`; CREATE TABLE `lost` (`id` int);",
            "/*M!999999\\- enable the sandbox mode */;",
            "/*! CREATE TABLE `x` (\n  `id` int\n) */;",
            "set autocommit=0\nCREATE TABLE `lost` (\n  `id` int\n);",
            "GRANT SELECT ON `app`.* TO `x`@`%`;",
            "DELIMITER ;;\nCREATE TABLE `lost` (\n  `id` int\n);;\nDELIMITER ;",
            "DELIMITER ;;\nCREATE DEFINER=`root`@`%` PROCEDURE `p`()\nSELECT 1 ;;\nCREATE TABLE `lost` (\n  `id` int\n) ;;\nDELIMITER ;",
            "DELIMITER ;;\nCREATE DEFINER=`root`@`%` PROCEDURE `p`()\nSELECT 1;\n")) {
            assertThatThrownBy(() -> read(HEADER + TABLE + statement + "\n", "app")).as(statement).isInstanceOf(MySqlDdlException.class).hasMessageStartingWith("dump.sql:");
        }
    }

    @Test
    void aViewThatMysqldumpCouldNotDumpFails()
    {
        assertThatThrownBy(() -> read(HEADER + TABLE + PLACEHOLDERS + VIEWS.replaceAll("(?s)/\\*!50001 VIEW `sent_orders`.*?;", ";"), "app")).isInstanceOf(MySqlDdlException.class);
        assertThatThrownBy(() -> read(HEADER + TABLE + PLACEHOLDERS, "app")).isInstanceOf(MySqlDdlException.class)
            .hasMessage("dump.sql:" + (lines(HEADER + TABLE) + 5) + ": the file has mysqldump's placeholder of the view app.order_count, but not the view");
    }

    @Test
    void theSchemaOfAFileWithoutUseIsTheGivenOne() throws IOException
    {
        assertThat(read(TABLE, "shop").result().informationSchema().getSchemata()).extracting(schema -> schema.getSchemaName()).containsExactly("shop");
        assertThat(read("USE `app`;\n" + TABLE, "shop").result().informationSchema().getSchemata()).extracting(schema -> schema.getSchemaName()).containsExactly("app");
        assertThat(MySqlDdlReader.read(dir.resolve("dump.sql"), "shop").informationSchema().getTables()).hasSize(1);
        Files.move(dir.resolve("dump.sql"), dir.resolve("base.dump.sql"));
        Files.writeString(dir.resolve("base.dump.sql"), TABLE);
        assertThat(MySqlDdlReader.read(dir.resolve("base.dump.sql"), "shop").informationSchema().getSchemata()).extracting(schema -> schema.getSchemaName()).containsExactly("shop");
        assertThat(MySqlDdlReader.read(dir.resolve("base.dump.sql")).informationSchema().getSchemata()).extracting(schema -> schema.getSchemaName()).containsExactly("base");

        assertThatThrownBy(() -> read(TABLE, null)).isInstanceOf(MySqlDdlException.class)
            .hasMessage("dump.sql:4: no schema for orders. The file is mysqldump output that does not name its database. Set schemas = listOf(\"…\") in jooqSchemaSnapshot { }"
                + " (without the Gradle plugin, the property defaultSchema of MySqlSnapshotDatabase or the parameter defaultSchema of MySqlDdlReader), or dump again with mysqldump --databases."
                + " You can also add a USE statement to the file");
    }

    @Test
    void theHeaderOfMysqldumpNamesTheSchemaOfWhatFollowsIt() throws IOException
    {
        assertThat(schemas(HEADER + TABLE, null)).containsExactly("app");
        // Also where the configuration has another name: it has to fail as a schema that the file does not hold.
        assertThat(schemas(HEADER + TABLE, "shop")).containsExactly("app");
        assertThat(schemas(HEADER + "USE `other`;\n" + TABLE, null)).containsExactly("other");

        String other = HEADER.replace("Database: app", "Database: it's other");
        assertThat(schemas(HEADER + TABLE + other + TABLE, null)).containsExactly("app", "it's other");
        assertThat(schemas("USE `first`;\n" + TABLE + HEADER + TABLE + "USE `last`;\n" + TABLE, null)).containsExactly("first", "app", "last");
        assertThat(schemas(HEADER + TABLE + other + TABLE, "app")).containsExactly("app", "it's other");
        // A dump with --skip-comments and one with its header, joined by hand.
        assertThat(schemas("USE app;\n" + TABLE + other + TABLE, "app")).containsExactly("app", "it's other");
        assertThat(schemas(TABLE + other + TABLE, "app")).containsExactly("app", "it's other");
        // The header of --all-databases names none.
        assertThat(schemas("USE `first`;\n" + TABLE + HEADER.replace("Database: app", "Database: ") + TABLE, "app")).containsExactly("first", "app");
        assertThatThrownBy(() -> read(HEADER + TABLE + HEADER.replace("Database: app", "Database: ") + TABLE, null)).hasMessageContaining(": no schema for orders");

        Files.writeString(dir.resolve("base.dump.sql"), HEADER + TABLE);
        assertThat(MySqlDdlReader.read(dir.resolve("base.dump.sql")).informationSchema().getSchemata()).extracting(schema -> schema.getSchemaName()).containsExactly("app");
        // Without the line above it, this is a comment.
        assertThatThrownBy(() -> read("-- Host: 127.0.0.1    Database: app\nCREATE TABLE `t` (\n  `id` int\n);\n", null)).hasMessageStartingWith("dump.sql:2: no schema for t; qualify the name");
    }

    @Test
    void aHeaderInsideAStatementNamesNoSchema() throws IOException
    {
        String decoy = "\n-- MySQL dump 10.13\n--\n-- Host: localhost    Database: decoy\n";
        for (String statement : List.of(
            "DELIMITER ;;\nCREATE DEFINER=`root`@`%` PROCEDURE `p`()\nBEGIN" + decoy + "SELECT 1;\nEND ;;\nDELIMITER ;\n",
            "DELIMITER ;;\n/*!50003 CREATE*/ /*!50017*/ /*!50003 TRIGGER `b` BEFORE INSERT ON `orders` FOR EACH ROW BEGIN" + decoy + "SET NEW.state = 'NEW';\nEND */;;\nDELIMITER ;\n",
            "DELIMITER ;;\nCREATE PROCEDURE `own`.`p`()\nBEGIN" + decoy + "SELECT 1;\nEND\n;;\nDELIMITER ;\n",
            "CREATE VIEW `v` AS select '" + decoy + "' AS `x` from `x`;\n")) {
            assertThat(schemas("USE `app`;\n" + statement + TABLE, null)).as(statement).containsOnly("app");
        }
        assertThatThrownBy(() -> read("USE `app`;\n/*" + decoy + "*/\n" + TABLE, null)).isInstanceOf(MySqlDdlException.class);
    }

    @Test
    void aFileThatMayBeCutOffGivesAWarning() throws IOException
    {
        String completed = "-- Dump completed on 2026-12-11  9:18:03\n";
        String warning = "dump.sql may be cut off: it has the header comment of mysqldump, but not the line -- Dump completed, which mysqldump writes last";

        for (String complete : List.of(HEADER + TABLE + completed, HEADER + TABLE + "-- Dump completed\n", HEADER + TABLE + completed + HEADER + TABLE.replace("`orders`", "`x`") + completed, TABLE)) {
            assertThat(read(complete, "app").result().warnings()).as(complete).isEmpty();
        }
        for (String cutOff : List.of(HEADER + TABLE, HEADER.replace("Database: app", "Database: ") + TABLE, HEADER + TABLE + HEADER + TABLE.replace("`orders`", "`x`") + completed,
            HEADER + TABLE + "CREATE VIEW `v` AS select '\n-- Dump completed\n' AS `x` from `x`;\n")) {
            assertThat(read(cutOff, "app").result().warnings()).as(cutOff).containsExactly(warning);
        }
    }

    @Test
    void useIsReadInEveryFormThatTheClientTakes() throws IOException
    {
        for (String use : List.of("USE `shop`;", "use `shop`;", "Use shop;", "USE   shop  ;  ", "  USE shop", "USE shop; -- the shop; it is", "USE `shop` ; # comment", "use shop /* comment */;", "USE shop; /* comment */",
            "USE \"shop\";")) {
            assertThat(schemas(use + "\n" + TABLE, "other")).as(use).containsExactly("shop");
        }
        assertThat(schemas("use `we``ird; -- name`;\n" + TABLE, "other")).containsExactly("we`ird; -- name");
        assertThat(schemas("USE my-shop;\n" + TABLE, "other")).containsExactly("my-shop");
    }

    @Test
    void aQualifiedNameGoesBeforeUseAndATableOfAnotherSchemaCanHaveTheSameName() throws IOException
    {
        InformationSchema info = read("USE `a`;\n" + TABLE + TABLE.replace("CREATE TABLE `orders`", "CREATE TABLE `b`.`orders`").replace("DROP TABLE IF EXISTS `orders`;\n", "") + """
            CREATE TABLE `lines` (
              `id` int NOT NULL,
              CONSTRAINT `to_a` FOREIGN KEY (`id`) REFERENCES `orders` (`id`),
              CONSTRAINT `to_b` FOREIGN KEY (`id`) REFERENCES `b`.`orders` (`id`)
            ) ENGINE=InnoDB;
            """, null).result().informationSchema();

        assertThat(info.getTables()).extracting(table -> table.getTableSchema() + "." + table.getTableName()).containsExactly("a.orders", "b.orders", "a.lines");
        assertThat(info.getReferentialConstraints()).extracting(key -> key.getConstraintName() + " " + key.getUniqueConstraintSchema()).containsExactly("to_a a", "to_b b");
    }

    @Test
    void mysqlsOwnSchemasAreLeftOut() throws IOException
    {
        String mysql = "USE `mysql`;\n" + """
            CREATE TABLE IF NOT EXISTS `general_log` (
              `event_time` something odd
            ) ENGINE=CSV;
            /*!50001 CREATE VIEW `v` AS SELECT\s
             1 AS `id`*/;
            """ + CODE;
        InformationSchema info = read(HEADER.replace("Database: app", "Database: ") + mysql + "USE `app`;\n" + TABLE.replace("CREATE TABLE", "CREATE TABLE IF NOT EXISTS"), null).result().informationSchema();
        assertThat(info.getTables()).extracting(Table::getTableSchema).containsExactly("app");
        assertThat(read(HEADER + "USE `mysql`;\n" + CODE + "USE `app`;\n" + TABLE + "-- Dump completed\n", null).result().warnings()).isEmpty();

        // Not in a file that is no mysqldump output.
        assertThat(schemas("CREATE TABLE `sys`.`t` (\n  `id` int NOT NULL\n) ENGINE=InnoDB;\n", null)).containsExactly("sys");
    }

    @Test
    void aTableThatIsDroppedBeforeItIsCreatedIsRead() throws IOException
    {
        assertThat(schemas(TABLE.replace("DROP TABLE IF EXISTS", "DROP TABLE"), "app")).containsExactly("app");
    }

    @Test
    void aFileWithoutAnyTableFails()
    {
        assertThatThrownBy(() -> read(HEADER + CODE, "app")).isInstanceOf(MySqlDdlException.class)
            .hasMessage("dump.sql is mysqldump output without a CREATE TABLE. Dump the tables as well, without --no-create-info");
        assertThatThrownBy(() -> read(HEADER, "app")).isInstanceOf(MySqlDdlException.class).hasMessageContaining("without a CREATE TABLE");
    }

    @Test
    void aFileThatIsNotUtf8FailsWithTheWaysOutAndAByteOrderMarkIsIgnored() throws IOException
    {
        assertThat(read("\uFEFF" + TABLE, "app").result().informationSchema().getTables()).hasSize(1);

        Path file = dir.resolve("latin1.sql");
        Files.write(file, (TABLE + "INSERT INTO `orders` VALUES (1,_binary 'ÿþ');\n").getBytes(StandardCharsets.ISO_8859_1));
        assertThatThrownBy(() -> MySqlDdlReader.read(file, "app")).isInstanceOf(MySqlDdlException.class)
            .hasMessageStartingWith("latin1.sql is not valid UTF-8. ").hasMessageContaining("--no-data").hasMessageContaining("--hex-blob").hasMessageContaining("--default-character-set=utf8mb4");
    }

    @Test
    void theFormatIsToldFromTheStatements()
    {
        assertThat(MySqlSnapshotDialect.READER.foreignFormat("schema.sql", HEADER + TABLE + CODE)).isEqualTo("mysqldump output");
        assertThat(MySqlSnapshotDialect.READER.foreignFormat("schema.sql", TABLE + "SOMETHING NEW;\n")).isEqualTo("mysqldump output");
        assertThat(MySqlSnapshotDialect.READER.foreignFormat("schema.sql", "SOMETHING NEW;\n")).isNull();
        assertThat(MySqlSnapshotDialect.READER.foreignFormat("schema.sql", "")).isNull();
        assertThat(MySqlSnapshotDialect.READER.foreignFormat("schema.sql", """
            -- MySQL dump 10.13
            USE `app`;

            CREATE TABLE `t` (
              `id` int NOT NULL
            ) ENGINE=InnoDB;

            DELIMITER ;;
            CREATE PROCEDURE `app`.`p`()
            SELECT 1
            ;;
            DELIMITER ;
            """)).isNull();
    }

    private List<String> schemas(String content, String defaultSchema) throws IOException
    {
        return read(content, defaultSchema).result().informationSchema().getTables().stream().map(Table::getTableSchema).toList();
    }

    private static long lines(String text)
    {
        return text.lines().count();
    }

    private PartialSnapshotReadResult read(String content, String defaultSchema) throws IOException
    {
        Files.writeString(dir.resolve("dump.sql"), content);
        return MySqlDdlReader.readPartially(List.of(dir.resolve("dump.sql")), defaultSchema);
    }
}
