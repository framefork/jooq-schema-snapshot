package org.framefork.jooq.schema.snapshot.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.mysql.MySqlDdlReader.SchemaObject;
import org.framefork.schema.dump.DependencyLoadMode;
import org.framefork.schema.dump.GeneratedInvisiblePrimaryKeyMode;
import org.framefork.schema.dump.ObjectKind;
import org.framefork.schema.dump.UnreadableDefinitionMode;
import org.junit.jupiter.api.Test;

class MySqlSchemaDumperTest
{

    @Test
    void theHeaderModeWhenNeededLeavesOutOnlyThePlainProjectionsOfDumpedTables()
    {
        String plainProjection = "select `app`.`orders`.`id` AS `id`,`app`.`orders`.`status` AS `status` from `app`.`orders`";
        String computed = "select `o`.`id` AS `id`,count(0) AS `items` from `app`.`orders` `o` group by `o`.`id`";
        Set<SchemaObject> dumped = Set.of(new SchemaObject("app", "orders"));

        assertThat(MySqlSchemaDumper.needsHeader(plainProjection, dumped)).isFalse();
        assertThat(MySqlSchemaDumper.needsHeader(computed, dumped)).isTrue();
        // The reader types a plain projection from its table only when the table is in the snapshot.
        assertThat(MySqlSchemaDumper.needsHeader(plainProjection, Set.of())).isTrue();
        assertThat(MySqlSchemaDumper.needsHeader(null, dumped)).isTrue();
    }

    @Test
    void theLoaderReadsNoViewsOrRoutinesThatTheDumpLeavesOut()
    {
        DumpOptions.Builder options = DumpOptions.builder().includes("app\\..*").excludes("app\\.flyway_schema_history");

        assertThat(MySqlSchemaDumper.loadOptions(List.of("app"), options.build()).kinds()).containsExactlyInAnyOrder(ObjectKind.SCHEMA, ObjectKind.TYPE, ObjectKind.DOMAIN, ObjectKind.SEQUENCE,
            ObjectKind.TABLE, ObjectKind.FUNCTION, ObjectKind.PROCEDURE, ObjectKind.VIEW, ObjectKind.MATERIALIZED_VIEW);
        assertThat(MySqlSchemaDumper.loadOptions(List.of("app"), options.views(DumpMode.NONE).routines(DumpMode.NONE).build()))
            .satisfies(load -> assertThat(load.kinds()).containsExactlyInAnyOrder(ObjectKind.SCHEMA, ObjectKind.TYPE, ObjectKind.DOMAIN, ObjectKind.SEQUENCE, ObjectKind.TABLE))
            .satisfies(load -> assertThat(load.schemas()).containsExactly("app"))
            .satisfies(load -> assertThat(load.includes()).containsExactly("app\\..*"))
            .satisfies(load -> assertThat(load.excludes()).containsExactly("app\\.flyway_schema_history"))
            .satisfies(load -> assertThat(load.unreadableDefinitions()).isEqualTo(UnreadableDefinitionMode.SIGNATURES))
            .satisfies(load -> assertThat(load.dependencies()).isEqualTo(DependencyLoadMode.IGNORE))
            .satisfies(load -> assertThat(load.generatedInvisiblePrimaryKeys()).isEqualTo(GeneratedInvisiblePrimaryKeyMode.SERVER));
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
