package org.framefork.jooq.schema.snapshot;

import java.sql.Connection;
import java.sql.SQLException;
import org.jooq.util.xml.jaxb.InformationSchema;

/**
 * One SQL dialect: how its schema is dumped into a snapshot {@code .sql}, how that {@code .sql} is read, and which jOOQ {@code Database}
 * classes pair with it. Implementations are found with {@link java.util.ServiceLoader}, see {@link SnapshotDialects}.
 */
public interface SnapshotDialect
{

    /** The value of {@code jooqSchemaSnapshot { dialect = "…" }}, such as {@code "mysql"}. Lower case and stable. */
    String id();

    /** The fully qualified name of the jOOQ {@code Database} that reads the snapshot {@code .sql} directly, through its {@code scripts} property. */
    String snapshotDatabaseClass();

    /** The fully qualified name of jOOQ's own {@code Database} for a live database of this dialect. Only the drift check uses it. */
    String liveDatabaseClass();

    /** The JDBC driver class the dumper and the live side of the drift check use. */
    String jdbcDriverClass();

    SnapshotReader reader();

    SchemaDumper dumper();

    /**
     * Puts back what jOOQ's {@code XMLGenerator} loses when it exports the live database, so the live model compares equal with the reader's model.
     * The default does nothing.
     *
     * @param liveModel the model {@code XMLGenerator} exported from the live database, changed in place
     * @param connection a connection to the same database
     */
    default void completeLiveModel(InformationSchema liveModel, Connection connection) throws SQLException
    {
    }

}
