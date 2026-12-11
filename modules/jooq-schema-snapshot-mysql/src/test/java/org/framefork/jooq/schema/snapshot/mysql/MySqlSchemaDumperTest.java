package org.framefork.jooq.schema.snapshot.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.SnapshotFile;
import org.framefork.jooq.schema.snapshot.SnapshotObject;
import org.framefork.jooq.schema.snapshot.ViewColumnHeader;
import org.framefork.jooq.schema.snapshot.mysql.MySqlDdlReader.SchemaObject;
import org.junit.jupiter.api.Test;

class MySqlSchemaDumperTest
{

    @Test
    void normalizingDropsTheAutoIncrementCounterAndTheDefiner()
    {
        assertThat(MySqlSchemaDumper.normalize("CREATE TABLE `t` (\n  `id` int NOT NULL AUTO_INCREMENT\n) ENGINE=InnoDB AUTO_INCREMENT=387 DEFAULT CHARSET=utf8mb4"))
            .isEqualTo("CREATE TABLE `t` (\n  `id` int NOT NULL AUTO_INCREMENT\n) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");
        assertThat(MySqlSchemaDumper.normalize("CREATE ALGORITHM=UNDEFINED DEFINER=`app-definer`@`localhost` SQL SECURITY DEFINER VIEW `v` AS select 1 AS `a`"))
            .isEqualTo("CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `v` AS select 1 AS `a`");
    }

    @Test
    void normalizingLeavesTextThatLooksLikeAnAutoIncrementCounter()
    {
        assertThat(MySqlSchemaDumper.normalize("CREATE TABLE `t` (\n  `id` int NOT NULL COMMENT 'x AUTO_INCREMENT=5'\n) ENGINE=InnoDB AUTO_INCREMENT=7 COMMENT='y AUTO_INCREMENT=6'"))
            .isEqualTo("CREATE TABLE `t` (\n  `id` int NOT NULL COMMENT 'x AUTO_INCREMENT=5'\n) ENGINE=InnoDB COMMENT='y AUTO_INCREMENT=6'");
        String view = "CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `v` AS select ' AUTO_INCREMENT=5' AS `a`";
        assertThat(MySqlSchemaDumper.normalize(view)).isEqualTo(view);
    }

    @Test
    void normalizingDropsEveryFormOfADefinerButNoTextThatLooksLikeOne()
    {
        String expected = "CREATE ALGORITHM=MERGE SQL SECURITY INVOKER VIEW `v` AS select ' DEFINER=`a`@`b`' AS `a`";
        for (String definer : List.of("`we``ird`@`%`", "``@`localhost`", "`a`@``", "`a@b SQL SECURITY`@`10.0.0.%`", "`a VIEW `` x`@`%`")) {
            assertThat(MySqlSchemaDumper.normalize(expected.replace("SQL SECURITY INVOKER", "DEFINER=" + definer + " SQL SECURITY INVOKER"))).as(definer).isEqualTo(expected);
        }
        String table = "CREATE TABLE `t` (\n  `id` int NOT NULL COMMENT 'x DEFINER=`a`@`b`'\n) ENGINE=InnoDB";
        assertThat(MySqlSchemaDumper.normalize(table)).isEqualTo(table);
    }

    @Test
    void aViewTakesTheSchemaQualifiedSelectInformationSchemaStores()
    {
        assertThat(MySqlSchemaDumper.withViewDefinition(
            "CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `v` AS select `s`.`id` AS `id` from `settings` `s`",
            "select `s`.`id` AS `id` from `app`.`settings` `s`"))
            .isEqualTo("CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `v` AS select `s`.`id` AS `id` from `app`.`settings` `s`");
    }

    @Test
    void aViewKeepsItsColumnListWhateverItsColumnsAreNamed()
    {
        assertThat(MySqlSchemaDumper.withViewDefinition(
            "CREATE ALGORITHM=UNDEFINED DEFINER=`root`@`%` SQL SECURITY DEFINER VIEW `s`.`v` (`a AS b`,`c`) AS select `x`.`id` AS `id` from `x`",
            "select `x`.`id` AS `id` from `s`.`x`"))
            .isEqualTo("CREATE ALGORITHM=UNDEFINED DEFINER=`root`@`%` SQL SECURITY DEFINER VIEW `s`.`v` (`a AS b`,`c`) AS select `x`.`id` AS `id` from `s`.`x`");
    }

    @Test
    void theObjectNameGetsItsSchema()
    {
        assertThat(MySqlSchemaDumper.qualify("CREATE TABLE `t` (\n  `t` int NOT NULL\n) ENGINE=InnoDB", new MySqlSchemaDumper.DumpedObject("app-main", "t", false)))
            .isEqualTo("CREATE TABLE `app-main`.`t` (\n  `t` int NOT NULL\n) ENGINE=InnoDB");
        assertThat(MySqlSchemaDumper.qualify("CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `v` AS select `x`.`v` AS `v` from `s`.`x`", new MySqlSchemaDumper.DumpedObject("s", "v", true)))
            .isEqualTo("CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `s`.`v` AS select `x`.`v` AS `v` from `s`.`x`");
        assertThat(MySqlSchemaDumper.qualify("CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `v` (`a`) AS select `x`.`v` AS `v` from `s`.`x`", new MySqlSchemaDumper.DumpedObject("s", "v", true)))
            .isEqualTo("CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `s`.`v` (`a`) AS select `x`.`v` AS `v` from `s`.`x`");
        // SHOW CREATE VIEW qualifies the name of a view outside the connection's current database.
        assertThat(MySqlSchemaDumper.qualify("CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `s`.`v` AS select `x`.`v` AS `v` from `s`.`x`", new MySqlSchemaDumper.DumpedObject("s", "v", true)))
            .isEqualTo("CREATE ALGORITHM=UNDEFINED SQL SECURITY DEFINER VIEW `s`.`v` AS select `x`.`v` AS `v` from `s`.`x`");
    }

    @Test
    void tablesComeBeforeViewsEachBySchemaAndNameWhateverOrderTheDatabaseListsThem()
    {
        List<SnapshotObject> objects = List.of(
            SnapshotObject.view("reporting", "a_view", List.of(), "CREATE VIEW a"),
            SnapshotObject.view("app-main", "z_view", List.of(), "CREATE VIEW z"),
            SnapshotObject.table("reporting", "B_table", "CREATE TABLE B"),
            SnapshotObject.table("reporting", "a_table", "CREATE TABLE a"),
            SnapshotObject.table("app-main", "orders", "CREATE TABLE orders"),
            SnapshotObject.table("app-main", "order_items", "CREATE TABLE order_items"));
        List<String> expected = List.of(
            "app-main.order_items", "app-main.orders", "reporting.B_table", "reporting.a_table",
            "app-main.z_view", "reporting.a_view");

        Random random = new Random(42);
        for (int i = 0; i < 20; i++) {
            List<SnapshotObject> shuffled = new ArrayList<>(objects);
            Collections.shuffle(shuffled, random);
            assertThat(SnapshotFile.sorted(shuffled)).extracting(o -> o.schema() + "." + o.name()).containsExactlyElementsOf(expected);
        }
    }

    @Test
    void strippingTableOptionsLeavesTheColumnsTheCommentAndThePartitioning()
    {
        String createTable = """
            CREATE TABLE `app`.`orders` (
              `id` int NOT NULL,
              `name` varchar(10) COLLATE utf8mb4_bin NOT NULL
            ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci ROW_FORMAT=DYNAMIC STATS_PERSISTENT=0 COMMENT='ENGINE=MyISAM stays'
            /*!50100 PARTITION BY HASH (`id`)
            PARTITIONS 4 */""";

        assertThat(MySqlSchemaDumper.stripTableOptions(createTable)).isEqualTo("""
            CREATE TABLE `app`.`orders` (
              `id` int NOT NULL,
              `name` varchar(10) COLLATE utf8mb4_bin NOT NULL
            ) STATS_PERSISTENT=0 COMMENT='ENGINE=MyISAM stays'
            /*!50100 PARTITION BY HASH (`id`)
            PARTITIONS 4 */""");
        assertThat(MySqlSchemaDumper.stripTableOptions("CREATE TABLE `app`.`t` (\n  `id` int NOT NULL\n) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"))
            .isEqualTo("CREATE TABLE `app`.`t` (\n  `id` int NOT NULL\n)");
        // A quoted value before the options is not searched for them.
        assertThat(MySqlSchemaDumper.stripTableOptions("CREATE TABLE `app`.`t` (\n  `id` int NOT NULL\n) CONNECTION='x ENGINE=y' ENGINE=FEDERATED COLLATE=utf8mb4_bin"))
            .isEqualTo("CREATE TABLE `app`.`t` (\n  `id` int NOT NULL\n) CONNECTION='x ENGINE=y'");
    }

    @Test
    void strippingTableOptionsKeepsACharacterSetThatTheLengthOfATextColumnDependsOn()
    {
        assertThat(MySqlSchemaDumper.stripTableOptions("CREATE TABLE `app`.`t` (\n  `a` text\n) ENGINE=InnoDB DEFAULT CHARSET=utf16 COLLATE=utf16_bin"))
            .isEqualTo("CREATE TABLE `app`.`t` (\n  `a` text\n) DEFAULT CHARSET=utf16");
    }

    @Test
    void theHeaderModeDecidesWhichViewsGetAHeader()
    {
        String plainProjection = "select `app`.`orders`.`id` AS `id`,`app`.`orders`.`status` AS `status` from `app`.`orders`";
        String computed = "select `o`.`id` AS `id`,count(0) AS `items` from `app`.`orders` `o` group by `o`.`id`";
        Set<SchemaObject> dumped = Set.of(new SchemaObject("app", "orders"));

        assertThat(MySqlSchemaDumper.needsHeader(ViewColumnHeader.Mode.ALWAYS, plainProjection, dumped)).isTrue();
        assertThat(MySqlSchemaDumper.needsHeader(ViewColumnHeader.Mode.NEVER, computed, dumped)).isFalse();
        assertThat(MySqlSchemaDumper.needsHeader(ViewColumnHeader.Mode.WHEN_NEEDED, plainProjection, dumped)).isFalse();
        assertThat(MySqlSchemaDumper.needsHeader(ViewColumnHeader.Mode.WHEN_NEEDED, computed, dumped)).isTrue();
        // The reader types a plain projection from its table only when the table is in the snapshot.
        assertThat(MySqlSchemaDumper.needsHeader(ViewColumnHeader.Mode.WHEN_NEEDED, plainProjection, Set.of())).isTrue();
    }

    @Test
    void failsOnAnUnknownOrInvalidDialectOptionBeforeTouchingTheDatabase()
    {
        MySqlSchemaDumper dumper = new MySqlSchemaDumper();

        assertThatThrownBy(() -> dumper.dump(unusableConnection(), DumpOptions.builder().schemas("app").dialectOption("mysql.stripTableOption", "true").build()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Unknown dump options for the mysql dialect: mysql.stripTableOption; it knows mysql.stripTableOptions");
        assertThatThrownBy(() -> dumper.dump(unusableConnection(), DumpOptions.builder().schemas("app").dialectOption(MySqlSchemaDumper.STRIP_TABLE_OPTIONS, "yes").build()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("The dump option mysql.stripTableOptions takes true or false, not 'yes'");
    }

    @Test
    void theDefaultSchemaIsTheConnectionsCurrentDatabase() throws SQLException
    {
        assertThat(new MySqlSchemaDumper().defaultSchemas(connectionWithCatalog("app"))).containsExactly("app");
        assertThatThrownBy(() -> new MySqlSchemaDumper().defaultSchemas(connectionWithCatalog(null)))
            .isInstanceOf(SQLException.class)
            .hasMessageContaining("no current database");
    }

    private static Connection unusableConnection()
    {
        return (Connection) Proxy.newProxyInstance(MySqlSchemaDumperTest.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
            throw new UnsupportedOperationException(method.getName());
        });
    }

    private static Connection connectionWithCatalog(String catalog)
    {
        return (Connection) Proxy.newProxyInstance(MySqlSchemaDumperTest.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
            if (method.getName().equals("getCatalog")) {
                return catalog;
            }
            throw new UnsupportedOperationException(method.getName());
        });
    }
}
