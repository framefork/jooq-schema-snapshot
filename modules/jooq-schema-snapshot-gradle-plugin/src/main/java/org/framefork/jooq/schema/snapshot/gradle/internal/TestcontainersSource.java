package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.framefork.jooq.schema.snapshot.testcontainers.DialectTestcontainers;
import org.framefork.jooq.schema.snapshot.testcontainers.DialectTestcontainersLookup;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;
import org.jspecify.annotations.Nullable;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * A throwaway database from the dialect's {@link DialectTestcontainers}. The only class of the plugin that references Testcontainers: the worker loads
 * it by name, and only with the Testcontainers source, so the JDBC source runs with no Testcontainers on the classpath.
 */
final class TestcontainersSource implements DatabaseSource
{

    private static final Logger log = Logging.getLogger(TestcontainersSource.class);

    private final DatabaseParameters parameters;
    private final DialectTestcontainers testcontainers;
    private final String image;
    private @Nullable JdbcDatabaseContainer<?> container;

    /** Called reflectively by {@link SnapshotDatabaseWork}. */
    TestcontainersSource(DatabaseParameters parameters)
    {
        this.parameters = parameters;
        this.testcontainers = DialectTestcontainersLookup.find(parameters.getDialect().get());
        this.image = parameters.getImage().getOrElse(testcontainers.defaultImage());
    }

    @Override
    public void open()
    {
        JdbcDatabaseContainer<?> created = testcontainers.create(DockerImageName.parse(image));
        String databaseName = parameters.getDatabaseName().getOrNull();
        if (databaseName != null) {
            created.withDatabaseName(databaseName);
        }
        String username = parameters.getUsername().getOrNull();
        if (username != null) {
            created.withUsername(username);
        }
        String password = parameters.getPassword().getOrNull();
        if (password != null) {
            created.withPassword(password);
        }
        if (parameters.getTmpfs().get()) {
            created.withTmpFs(Map.of(testcontainers.dataDirectory(), "rw"));
        }
        created.withEnv(parameters.getEnv().get());
        List<String> command = parameters.getCommand().get();
        if (!command.isEmpty()) {
            created.withCommand(command.toArray(String[]::new));
        }
        created.withLabels(parameters.getLabels().get());
        Duration startupTimeout = parameters.getStartupTimeout().getOrNull();
        if (startupTimeout != null) {
            created.withStartupTimeout(startupTimeout);
        }
        container = created;
        long started = System.nanoTime();
        created.start();
        log.lifecycle("[jooq-schema-snapshot] {} started in {} ms", image, Workers.millisSince(started));
    }

    @Override
    public String jdbcUrl()
    {
        return started().getJdbcUrl();
    }

    @Override
    public String username()
    {
        return started().getUsername();
    }

    @Override
    public String password()
    {
        return started().getPassword();
    }

    @Override
    public Connection privilegedConnection() throws SQLException
    {
        return testcontainers.privilegedConnection(started());
    }

    @Override
    public String describe()
    {
        return "the container " + image;
    }

    @Override
    public void close()
    {
        JdbcDatabaseContainer<?> running = container;
        if (running != null) {
            running.stop();
            container = null;
        }
    }

    private JdbcDatabaseContainer<?> started()
    {
        JdbcDatabaseContainer<?> running = container;
        if (running == null) {
            throw new IllegalStateException("The container is not started");
        }
        return running;
    }

}
