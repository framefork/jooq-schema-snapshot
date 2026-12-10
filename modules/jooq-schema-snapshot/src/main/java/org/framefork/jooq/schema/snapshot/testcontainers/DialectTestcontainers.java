package org.framefork.jooq.schema.snapshot.testcontainers;

import java.sql.Connection;
import java.sql.SQLException;
import org.testcontainers.containers.JdbcDatabaseContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Starts a throwaway database of one dialect, for the dump and the drift check. Implementations are found with {@link java.util.ServiceLoader}.
 *
 * <p>{@link DialectTestcontainersLookup} finds them. It is separate from {@link org.framefork.jooq.schema.snapshot.SnapshotDialect}, so loading a dialect never needs Testcontainers on the classpath:
 * code generation and a dump of an existing database run without it.
 */
public interface DialectTestcontainers
{

    /** The {@link org.framefork.jooq.schema.snapshot.SnapshotDialect#id()} this factory serves. */
    String dialectId();

    /** The image used when the build names none, such as {@code mysql:8.4}. */
    String defaultImage();

    /** The container's data directory, to mount on tmpfs, such as {@code /var/lib/mysql}. */
    String dataDirectory();

    /** A container, not started yet, for the image, which may be a compatible substitute such as a prebuilt image with a schema already in it. */
    JdbcDatabaseContainer<?> create(DockerImageName image);

    /** A connection that sees every object of every schema, which the dumper needs; the application user may not see every view definition. */
    Connection privilegedConnection(JdbcDatabaseContainer<?> container) throws SQLException;

}
