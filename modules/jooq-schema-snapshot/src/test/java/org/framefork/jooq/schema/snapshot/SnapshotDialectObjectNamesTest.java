package org.framefork.jooq.schema.snapshot;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class SnapshotDialectObjectNamesTest
{

    @Test
    void theDefaultDumpsTheSchemasWithoutPatternsAndNamesTheStatements() throws Exception
    {
        List<DumpOptions> dumped = new ArrayList<>();
        SnapshotDialect dialect = dialect(options -> {
            dumped.add(options);
            return "app.orders\napp.customers\napp.orders\nreporting.daily\napp";
        });

        assertThat(dialect.objectNames(null, List.of("app", "reporting"))).as("without the statement about the schema app")
            .containsExactly("app.customers", "app.orders", "reporting.daily");
        assertThat(dumped).containsExactly(DumpOptions.builder().schemas("app", "reporting").views(DumpMode.FULL).viewColumnHeader(ViewColumnHeader.Mode.NEVER).build());
    }

    @Test
    void theDefaultViewNamesAreTheOnesADumpWithoutViewsLacks() throws Exception
    {
        SnapshotDialect dialect = dialect(options -> "app.orders" + (options.views() == DumpMode.NONE ? "" : "\napp.order_totals") + (options.routines() == DumpMode.NONE ? "" : "\napp.add(integer)"));

        assertThat(dialect.viewNames(null, List.of("app"))).containsExactly("app.order_totals");
    }

    @Test
    void theDefaultFindsNoViewsForADumperThatDoesNotSupportTheModes() throws Exception
    {
        assertThat(dialect(options -> "app.orders\napp.order_totals").viewNames(null, List.of("app"))).isEmpty();
    }

    /** A dialect whose dump is one name per line. */
    private static SnapshotDialect dialect(Function<DumpOptions, String> dump)
    {
        return new SnapshotDialectsTest.FakeDialect()
        {
            @Override
            public SchemaDumper dumper()
            {
                return new SchemaDumper()
                {
                    @Override
                    public String dump(Connection connection, DumpOptions options)
                    {
                        return dump.apply(options);
                    }

                    @Override
                    public List<String> defaultSchemas(Connection connection)
                    {
                        return List.of();
                    }
                };
            }

            @Override
            public SnapshotReader reader()
            {
                return new SnapshotReader()
                {
                    @Override
                    public SnapshotReadResult read(Collection<Path> filesOrDirectories)
                    {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public List<SnapshotStatement> statements(String fileName, String content)
                    {
                        List<SnapshotStatement> statements = new ArrayList<>();
                        List<String> lines = content.lines().toList();
                        for (int i = 0; i < lines.size(); i++) {
                            String[] name = lines.get(i).split("\\.");
                            statements.add(name.length == 1
                                ? new SnapshotStatement(null, name[0], lines.get(i), i + 1)
                                : new SnapshotStatement(name[0], name[1], lines.get(i), i + 1));
                        }
                        return statements;
                    }
                };
            }
        };
    }

}
