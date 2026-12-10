package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * The database a dump comes from, open for the duration of one task run: a Testcontainers container ({@link TestcontainersSource}) or an existing
 * database ({@link JdbcSource}). The plugin's own abstraction, not an SPI: outside Gradle, the dumper takes any connection.
 */
interface DatabaseSource extends AutoCloseable
{

    /** Starts the container, or checks the connection settings. */
    void open() throws Exception;

    /** The application user's JDBC URL, which the migrations run against. */
    String jdbcUrl();

    String username();

    String password();

    /** A new connection that sees every object of every schema, for the dumper and jOOQ's live side. The caller closes it. */
    Connection privilegedConnection() throws SQLException;

    /** Names the source in messages, such as {@code the container mysql:8.4.10}. */
    String describe();

    /** Stops the container, or does nothing; the JDBC source's connections are closed by their users. */
    @Override
    void close();

}
