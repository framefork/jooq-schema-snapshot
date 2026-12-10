package org.framefork.jooq.schema.snapshot;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeSet;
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

    /**
     * The qualified names ({@code schema.name}) of every object the dumper dumps from these schemas when no include or exclude pattern applies. The
     * drift check leaves the objects the patterns exclude out of jOOQ's live side with it.
     *
     * <p>The default dumps the schemas and splits the dump into statements, which works for any dialect but reads every object's definition, and
     * fails on an object that cannot be dumped. A dialect should override it with a query of its catalog.
     */
    default SortedSet<String> objectNames(Connection connection, List<String> schemas) throws SQLException
    {
        String dump = dumper().dump(connection, DumpOptions.builder().schemas(schemas).viewColumnHeader(ViewColumnHeader.Mode.NEVER).build());
        SortedSet<String> names = new TreeSet<>();
        for (SnapshotStatement statement : reader().statements("objects.sql", dump)) {
            names.add(statement.qualifiedName());
        }
        return names;
    }

}
