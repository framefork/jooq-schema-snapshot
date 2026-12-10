package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Properties;
import org.gradle.api.GradleException;
import org.jspecify.annotations.Nullable;

/**
 * An existing database by JDBC URL. The driver is instantiated from the worker's class loader and asked directly, because {@code DriverManager}
 * refuses a driver from another class loader than its caller's, and in a long-lived Gradle daemon it may have been initialized long before.
 */
final class JdbcSource implements DatabaseSource
{

    private final String driverClass;
    private final String url;
    private final String username;
    private final String password;
    private final String privilegedUsername;
    private final String privilegedPassword;
    private @Nullable Driver driver;

    JdbcSource(String driverClass, String url, String username, String password, String privilegedUsername, String privilegedPassword)
    {
        this.driverClass = driverClass;
        this.url = url;
        this.username = username;
        this.password = password;
        this.privilegedUsername = privilegedUsername;
        this.privilegedPassword = privilegedPassword;
    }

    @Override
    public void open() throws Exception
    {
        driver = driver(driverClass);
        if (!driver.acceptsURL(url)) {
            throw new GradleException("The JDBC driver " + driverClass + " does not accept the URL " + url);
        }
    }

    @Override
    public String jdbcUrl()
    {
        return url;
    }

    @Override
    public String username()
    {
        return username;
    }

    @Override
    public String password()
    {
        return password;
    }

    @Override
    public Connection privilegedConnection() throws SQLException
    {
        Driver opened = driver;
        if (opened == null) {
            throw new IllegalStateException("The JDBC source is not open");
        }
        return connect(opened, url, privilegedUsername, privilegedPassword, new Properties());
    }

    @Override
    public String describe()
    {
        return "the database " + url;
    }

    @Override
    public void close()
    {
    }

    /** The driver of this class, instantiated from the thread's context class loader. */
    static Driver driver(String driverClass) throws ReflectiveOperationException
    {
        return Class.forName(driverClass, true, Thread.currentThread().getContextClassLoader()).asSubclass(Driver.class).getConstructor().newInstance();
    }

    /** Connects through the driver, with the user and password on top of {@code properties}. */
    static Connection connect(Driver driver, String url, String username, String password, Properties properties) throws SQLException
    {
        Properties all = new Properties();
        all.putAll(properties);
        if (!username.isEmpty()) {
            all.setProperty("user", username);
        }
        if (!password.isEmpty()) {
            all.setProperty("password", password);
        }
        Connection connection = driver.connect(url, all);
        if (connection == null) {
            throw new SQLException("The JDBC driver " + driver.getClass().getName() + " does not accept the URL " + url);
        }
        return connection;
    }

}
