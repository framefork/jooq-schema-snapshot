package org.framefork.jooq.schema.snapshot.postgres;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;
import org.framefork.jooq.schema.snapshot.testcontainers.DialectTestcontainers;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Starts a throwaway PostgreSQL with Testcontainers' PostgreSQL module, which the caller puts on the classpath next to this artifact. Any image works
 * that behaves like the official {@code postgres} image.
 */
public final class PostgresTestcontainers implements DialectTestcontainers
{

    @Override
    public String dialectId()
    {
        return PostgresSnapshotDialect.ID;
    }

    @Override
    public String defaultImage()
    {
        return "postgres:18";
    }

    /**
     * The parent of the data directory, which is {@code /var/lib/postgresql/18/docker} in the official image of PostgreSQL 18 and
     * {@code /var/lib/postgresql/data} in that of PostgreSQL 17. The image of 17 declares its data directory as a volume of its own, so Docker mounts
     * that inside a tmpfs on the parent, and the data stays on the disk.
     */
    @Override
    public String dataDirectory()
    {
        return "/var/lib/postgresql";
    }

    @Override
    public JdbcDatabaseContainer<?> create(DockerImageName image)
    {
        PostgreSQLContainer container = new PostgreSQLContainer(image.asCompatibleSubstituteFor("postgres"));
        // Testcontainers waits for a log line to come twice, which an image with the data already in it logs once. The server that the official image
        // starts to initialize the data does not listen on TCP, so pg_isready finds only the one after it.
        container.setWaitStrategy(Wait.forSuccessfulCommand("pg_isready --host=127.0.0.1"));
        return container;
    }

    /** A connection as the container's own user, which the official image makes a superuser. */
    @Override
    public Connection privilegedConnection(JdbcDatabaseContainer<?> container) throws SQLException
    {
        Properties properties = new Properties();
        properties.setProperty("user", container.getUsername());
        properties.setProperty("password", container.getPassword());
        // Through the driver instance, not DriverManager, which refuses a driver from another class loader than the caller's.
        Connection connection = container.getJdbcDriverInstance().connect(container.getJdbcUrl(), properties);
        if (connection == null) {
            throw new SQLException("The JDBC driver does not accept the URL " + container.getJdbcUrl());
        }
        return connection;
    }
}
