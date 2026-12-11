package org.framefork.jooq.schema.snapshot.gradle.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.framefork.jooq.schema.snapshot.DumpMode;
import org.framefork.jooq.schema.snapshot.DumpOptions;
import org.framefork.jooq.schema.snapshot.SnapshotDialect;
import org.framefork.jooq.schema.snapshot.SnapshotStatement;
import org.junit.jupiter.api.Test;

class DumpedObjectsTest
{

    /** The flags jOOQ compiles its patterns with by default. */
    private static final int JOOQ_FLAGS = Pattern.COMMENTS | Pattern.CASE_INSENSITIVE;

    private static final Connection NO_CONNECTION = (Connection) Proxy.newProxyInstance(DumpedObjectsTest.class.getClassLoader(), new Class<?>[] {Connection.class},
        (proxy, method, arguments) -> {
            throw new UnsupportedOperationException(method.getName());
        });

    @Test
    void aDumpOfSchemasAloneHoldsNoObjects()
    {
        SnapshotStatement schema = new SnapshotStatement(null, "app", "COMMENT ON SCHEMA app IS 'the app';", 1);

        assertThat(DumpedObjects.names(List.of(schema))).isEmpty();
        assertThat(DumpedObjects.names(List.of(schema, new SnapshotStatement("app", "app", "CREATE TABLE app.app (id int);", 2)))).containsExactly("app.app");
    }

    @Test
    void nothingIsLeftOutWithoutPatternsAndWithViews() throws Exception
    {
        assertThat(DumpedObjects.leftOut(dialect(), NO_CONNECTION, DumpOptions.builder().schemas("app").routines(DumpMode.NONE).build())).isNull();
        assertThat(DumpedObjects.leftOut(dialect(), NO_CONNECTION, DumpOptions.builder().schemas("app").excludes("app\\.nothing").build())).isNull();
    }

    @Test
    void theNamesThePatternsRejectAreLeftOut() throws Exception
    {
        DumpOptions options = DumpOptions.builder().schemas("app").includes("app\\..*").excludes("app\\.(orders|weird\\.name)").build();

        assertThat(matched(options)).containsExactly("app.orders", "app.weird.name");
    }

    @Test
    void theViewsAreLeftOutWithTheModeNoneOnTopOfThePatterns() throws Exception
    {
        assertThat(matched(DumpOptions.builder().schemas("app").views(DumpMode.NONE).build())).containsExactly("app.order_totals");
        assertThat(matched(DumpOptions.builder().schemas("app").views(DumpMode.NONE).excludes("app\\.orders").build())).containsExactly("app.order_totals", "app.orders");
    }

    @Test
    void aNameThatDiffersOnlyByCaseIsNotLeftOut() throws Exception
    {
        DumpOptions options = DumpOptions.builder().schemas("app").excludes("app\\.(Orders|weird\\.name)").build();

        assertThat(matched(options)).containsExactly("app.Orders", "app.weird.name");
    }

    private static List<String> matched(DumpOptions options) throws Exception
    {
        Pattern pattern = Pattern.compile(String.valueOf(DumpedObjects.leftOut(dialect(), NO_CONNECTION, options)), JOOQ_FLAGS);
        return List.of("app.Orders", "app.add", "app.order_totals", "app.orders", "app.weird.name").stream().filter(name -> pattern.matcher(name).matches()).toList();
    }

    private static SnapshotDialect dialect()
    {
        return new CodegenConfigurationsTest.TestDialect()
        {

            @Override
            public SortedSet<String> objectNames(Connection connection, List<String> schemas)
            {
                return new TreeSet<>(List.of("app.Orders", "app.add", "app.order_totals", "app.orders", "app.weird.name"));
            }

            @Override
            public SortedSet<String> viewNames(Connection connection, List<String> schemas)
            {
                return new TreeSet<>(List.of("app.order_totals"));
            }

        };
    }

}
