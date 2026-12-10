package org.framefork.jooq.schema.snapshot.mysql;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;
import org.framefork.jooq.schema.snapshot.testcontainers.DialectTestcontainers;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Starts a throwaway MySQL with Testcontainers' MySQL module, which the caller puts on the classpath next to this artifact. Any image works that
 * behaves like the official {@code mysql} image, such as a prebuilt image with a schema already in it.
 */
public final class MySqlTestcontainers implements DialectTestcontainers
{

    @Override
    public String dialectId()
    {
        return MySqlSnapshotDialect.ID;
    }

    @Override
    public String defaultImage()
    {
        return "mysql:8.4";
    }

    @Override
    public String dataDirectory()
    {
        return "/var/lib/mysql";
    }

    @Override
    public JdbcDatabaseContainer<?> create(DockerImageName image)
    {
        return new MySQLContainer(image.asCompatibleSubstituteFor("mysql"));
    }

    /**
     * A root connection: the application user may not see every view definition. The MySQL module sets root's password to the container's
     * password; a prebuilt image must have been built the same way.
     */
    @Override
    public Connection privilegedConnection(JdbcDatabaseContainer<?> container) throws SQLException
    {
        Properties properties = new Properties();
        properties.setProperty("user", "root");
        properties.setProperty("password", container.getPassword());
        // Through the driver instance, not DriverManager, which refuses a driver from another class loader than the caller's.
        Connection connection = container.getJdbcDriverInstance().connect(container.getJdbcUrl(), properties);
        if (connection == null) {
            throw new SQLException("The JDBC driver does not accept the URL " + container.getJdbcUrl());
        }
        return connection;
    }
}
