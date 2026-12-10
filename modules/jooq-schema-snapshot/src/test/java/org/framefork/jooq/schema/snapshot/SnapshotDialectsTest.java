package org.framefork.jooq.schema.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SnapshotDialectsTest
{

    @TempDir
    Path tempDir;

    @Test
    void findsADialectById() throws IOException
    {
        try (URLClassLoader loader = loaderWithDialects(FakeDialect.class, OtherDialect.class)) {
            assertThat(SnapshotDialects.find("fake", loader)).isInstanceOf(FakeDialect.class);
            assertThat(SnapshotDialects.all(loader)).containsOnlyKeys("fake", "other");
        }
    }

    @Test
    void anUnknownIdListsTheIdsFound() throws IOException
    {
        try (URLClassLoader loader = loaderWithDialects(FakeDialect.class, OtherDialect.class)) {
            assertThatThrownBy(() -> SnapshotDialects.find("mysql", loader))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("No jOOQ schema snapshot dialect 'mysql' on the classpath; found fake, other. A dialect comes in its own artifact, such as org.framefork:jooq-schema-snapshot-mysql.");
        }
    }

    @Test
    void saysSoWhenThereIsNoDialectAtAll() throws IOException
    {
        try (URLClassLoader loader = loaderWithDialects()) {
            assertThatThrownBy(() -> SnapshotDialects.find("mysql", loader))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("on the classpath; there is none.");
        }
    }

    @Test
    void failsWhenTwoDialectsClaimTheSameId() throws IOException
    {
        try (URLClassLoader loader = loaderWithDialects(FakeDialect.class, SameIdDialect.class)) {
            assertThatThrownBy(() -> SnapshotDialects.find("fake", loader))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Two jOOQ schema snapshot dialects claim the id 'fake': " + FakeDialect.class.getName() + " and " + SameIdDialect.class.getName());
        }
    }

    /** A class loader over the test classes whose only service registration lists the given dialects. */
    private URLClassLoader loaderWithDialects(Class<?>... dialects) throws IOException
    {
        Path services = tempDir.resolve("META-INF/services/" + SnapshotDialect.class.getName());
        Files.createDirectories(services.getParent());
        Files.write(services, List.of(dialects).stream().map(Class::getName).toList());
        return new URLClassLoader(new URL[] {tempDir.toUri().toURL()}, getClass().getClassLoader());
    }

    public static class FakeDialect implements SnapshotDialect
    {

        @Override
        public String id()
        {
            return "fake";
        }

        @Override
        public String snapshotDatabaseClass()
        {
            return "com.example.FakeSnapshotDatabase";
        }

        @Override
        public String liveDatabaseClass()
        {
            return "com.example.FakeDatabase";
        }

        @Override
        public String jdbcDriverClass()
        {
            return "com.example.Driver";
        }

        @Override
        public SnapshotReader reader()
        {
            throw new UnsupportedOperationException();
        }

        @Override
        public SchemaDumper dumper()
        {
            return new SchemaDumper()
            {
                @Override
                public String dump(Connection connection, DumpOptions options)
                {
                    throw new UnsupportedOperationException();
                }

                @Override
                public List<String> defaultSchemas(Connection connection)
                {
                    return List.of();
                }
            };
        }

    }

    public static class OtherDialect extends FakeDialect
    {

        @Override
        public String id()
        {
            return "other";
        }

    }

    public static class SameIdDialect extends FakeDialect
    {
    }

}
