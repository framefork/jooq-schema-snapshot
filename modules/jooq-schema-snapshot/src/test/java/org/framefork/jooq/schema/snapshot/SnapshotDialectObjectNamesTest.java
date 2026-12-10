package org.framefork.jooq.schema.snapshot;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.junit.jupiter.api.Test;

class SnapshotDialectObjectNamesTest
{

    @Test
    void theDefaultDumpsTheSchemasWithoutPatternsAndNamesTheStatements() throws Exception
    {
        List<DumpOptions> dumped = new ArrayList<>();
        SnapshotDialect dialect = new SnapshotDialectsTest.FakeDialect()
        {
            @Override
            public SchemaDumper dumper()
            {
                return new SchemaDumper()
                {
                    @Override
                    public String dump(Connection connection, DumpOptions options)
                    {
                        dumped.add(options);
                        return "app.orders\napp.customers\napp.orders\nreporting.daily";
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
                            statements.add(new SnapshotStatement(name[0], name[1], lines.get(i), i + 1));
                        }
                        return statements;
                    }
                };
            }
        };

        assertThat(dialect.objectNames(null, List.of("app", "reporting"))).containsExactly("app.customers", "app.orders", "reporting.daily");
        assertThat(dumped).containsExactly(DumpOptions.builder().schemas("app", "reporting").viewColumnHeader(ViewColumnHeader.Mode.NEVER).build());
    }

}
