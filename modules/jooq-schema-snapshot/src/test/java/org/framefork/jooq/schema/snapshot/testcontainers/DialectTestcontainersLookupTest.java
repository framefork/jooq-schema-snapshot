package org.framefork.jooq.schema.snapshot.testcontainers;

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
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.utility.DockerImageName;

class DialectTestcontainersLookupTest
{

    @TempDir
    Path tempDir;

    @Test
    void findsTheFactoryOfADialect() throws IOException
    {
        try (URLClassLoader loader = loaderWith(FakeTestcontainers.class, OtherTestcontainers.class)) {
            assertThat(DialectTestcontainersLookup.find("fake", loader)).isInstanceOf(FakeTestcontainers.class);
            assertThat(DialectTestcontainersLookup.all(loader)).containsOnlyKeys("fake", "other");
        }
    }

    @Test
    void anUnknownDialectListsTheDialectsServed() throws IOException
    {
        try (URLClassLoader loader = loaderWith(FakeTestcontainers.class)) {
            assertThatThrownBy(() -> DialectTestcontainersLookup.find("mysql", loader))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("No Testcontainers support for the jOOQ schema snapshot dialect 'mysql' on the classpath; found it for fake.");
        }
        try (URLClassLoader loader = loaderWith()) {
            assertThatThrownBy(() -> DialectTestcontainersLookup.find("mysql", loader)).hasMessageContaining("there is none");
        }
    }

    @Test
    void failsWhenTwoFactoriesServeTheSameDialect() throws IOException
    {
        try (URLClassLoader loader = loaderWith(FakeTestcontainers.class, SameDialectTestcontainers.class)) {
            assertThatThrownBy(() -> DialectTestcontainersLookup.find("fake", loader))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(FakeTestcontainers.class.getName() + " and " + SameDialectTestcontainers.class.getName());
        }
    }

    private URLClassLoader loaderWith(Class<?>... factories) throws IOException
    {
        Path services = tempDir.resolve("META-INF/services/" + DialectTestcontainers.class.getName());
        Files.createDirectories(services.getParent());
        Files.write(services, List.of(factories).stream().map(Class::getName).toList());
        return new URLClassLoader(new URL[] {tempDir.toUri().toURL()}, getClass().getClassLoader());
    }

    public static class FakeTestcontainers implements DialectTestcontainers
    {

        @Override
        public String dialectId()
        {
            return "fake";
        }

        @Override
        public String defaultImage()
        {
            return "fake:1";
        }

        @Override
        public String dataDirectory()
        {
            return "/var/lib/fake";
        }

        @Override
        public JdbcDatabaseContainer<?> create(DockerImageName image)
        {
            throw new UnsupportedOperationException();
        }

        @Override
        public Connection privilegedConnection(JdbcDatabaseContainer<?> container)
        {
            throw new UnsupportedOperationException();
        }

    }

    public static class OtherTestcontainers extends FakeTestcontainers
    {

        @Override
        public String dialectId()
        {
            return "other";
        }

    }

    public static class SameDialectTestcontainers extends FakeTestcontainers
    {
    }

}
