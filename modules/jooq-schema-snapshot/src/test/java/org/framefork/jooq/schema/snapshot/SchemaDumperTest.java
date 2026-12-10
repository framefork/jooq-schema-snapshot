package org.framefork.jooq.schema.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SchemaDumperTest
{

    @TempDir
    Path tempDir;

    @Test
    void writesTheDumpIntoTheFileCreatingItsDirectories() throws Exception
    {
        Path file = tempDir.resolve("src/main/jooq/schema.sql");

        new FixedDumper("CREATE TABLE a;\n").dump(connection(), DumpOptions.defaults(), file);

        assertThat(file).content().isEqualTo("CREATE TABLE a;\n");
        assertThat(tempDir.resolve("src/main/jooq/.schema.sql.partial")).doesNotExist();
    }

    @Test
    void aFailedDumpLeavesTheExistingFileAsItWas() throws Exception
    {
        Path file = tempDir.resolve("schema.sql");
        Files.writeString(file, "committed");

        assertThatThrownBy(() -> new FixedDumper(null).dump(connection(), DumpOptions.defaults(), file)).isInstanceOf(SQLException.class);

        assertThat(file).hasContent("committed");
        try (var files = Files.list(tempDir)) {
            assertThat(files).containsExactly(file);
        }
    }

    private static Connection connection()
    {
        // The dumper under test never touches the connection.
        return (Connection) java.lang.reflect.Proxy.newProxyInstance(SchemaDumperTest.class.getClassLoader(), new Class<?>[] {Connection.class}, (proxy, method, args) -> {
            throw new UnsupportedOperationException(method.getName());
        });
    }

    /** Dumps a fixed content, or fails when there is none. */
    private record FixedDumper(@org.jspecify.annotations.Nullable String content) implements SchemaDumper
    {

        @Override
        public String dump(Connection connection, DumpOptions options) throws SQLException
        {
            if (content == null) {
                throw new SQLException("the database went away");
            }
            return content;
        }

        @Override
        public List<String> defaultSchemas(Connection connection)
        {
            return List.of();
        }

    }

}
