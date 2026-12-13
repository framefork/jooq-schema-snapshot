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
     * Whether the model half of the drift check compares two exports of jOOQ's {@code XMLGenerator}, one through {@link #snapshotDatabaseClass()} and one
     * through {@link #liveDatabaseClass()}. The default, {@code false}, compares the live export with the model {@link #reader()} reads.
     *
     * <p>The export loses some of what jOOQ knows about a database, such as enum literals and domains. A dialect whose reader gives a richer model
     * than the live export returns {@code true}: both sides then lose the same. The check reports no difference in what the export loses, so only its
     * other half, which compares the generated Java, covers that.
     *
     * <p>{@link #completeLiveModel} runs on the live export in both cases. It usually has nothing to do when this is {@code true}.
     */
    default boolean comparesExportedModels()
    {
        return false;
    }

    /**
     * The qualified names ({@code schema.name}) of every object in these schemas that the dumper can dump, routines and views included. The drift
     * check leaves the ones {@link DumpOptions#selects} rejects out of jOOQ's live side.
     *
     * <p>The names are bare, as {@link DumpOptions#selects} and jOOQ's own exclude patterns take them: a routine's name has no argument types, and an
     * overloaded routine is there once. The result does not depend on the {@link DumpMode}s. Schemas ({@link org.framefork.schema.dump.ObjectKind#SCHEMA}) are not
     * among the names.
     *
     * <p>The default dumps the schemas and splits the dump into statements. That reads every object's definition, fails on an object that cannot be
     * dumped, and gives the names {@link SnapshotReader#statements} gives. A dialect should override it with a query of its catalog, and has to when
     * its statement names hold argument types.
     */
    default SortedSet<String> objectNames(Connection connection, List<String> schemas) throws SQLException
    {
        return dumpedNames(connection, DumpOptions.builder().schemas(schemas).views(DumpMode.FULL).viewColumnHeader(ViewColumnHeader.Mode.NEVER).build());
    }

    /**
     * The qualified names ({@code schema.name}) of the views and materialized views in these schemas, a part of {@link #objectNames}. The drift check
     * leaves them out of jOOQ's live side when {@link DumpOptions#views()} is {@link DumpMode#NONE}. The result does not depend on the modes.
     *
     * <p>jOOQ's exclude patterns know names only. A routine that has the name of a view leaves the live side together with the view, and the drift
     * check then reports the routine as a difference.
     *
     * <p>The default dumps the schemas with and without views and gives the names that differ, so it is empty for a dumper that does not support
     * {@link DumpMode#NONE}. A dialect with such a dumper has to override it: otherwise, {@code verifyJooqSnapshot} with {@code generateViews = false}
     * reports every view as a difference. Any other dialect should override it with a query of its catalog.
     */
    default SortedSet<String> viewNames(Connection connection, List<String> schemas) throws SQLException
    {
        DumpOptions.Builder options = DumpOptions.builder().schemas(schemas).routines(DumpMode.NONE).viewColumnHeader(ViewColumnHeader.Mode.NEVER);
        SortedSet<String> names = dumpedNames(connection, options.views(DumpMode.FULL).build());
        names.removeAll(dumpedNames(connection, options.views(DumpMode.NONE).build()));
        return names;
    }

    private SortedSet<String> dumpedNames(Connection connection, DumpOptions options) throws SQLException
    {
        SortedSet<String> names = new TreeSet<>();
        for (SnapshotStatement statement : reader().statements("objects.sql", dumper().dump(connection, options))) {
            if (statement.schema() != null) {
                names.add(statement.qualifiedName());
            }
        }
        return names;
    }

}
