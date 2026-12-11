package org.framefork.jooq.schema.snapshot.postgres;

import org.framefork.jooq.schema.snapshot.SnapshotReader;
import org.framefork.jooq.schema.snapshot.SnapshotXMLDatabase;
import org.jooq.SQLDialect;
import org.jooq.meta.DefaultRelations;

/**
 * The jOOQ {@code Database} that generates from a PostgreSQL snapshot: the same code jOOQ's {@code PostgresDatabase} generates from the live database,
 * without one. Name it as the generator's database, with the property {@code scripts} set to the snapshot:
 *
 * <pre>
 * &lt;database&gt;
 *   &lt;name&gt;org.framefork.jooq.schema.snapshot.postgres.PostgresSnapshotDatabase&lt;/name&gt;
 *   &lt;properties&gt;&lt;property&gt;&lt;key&gt;scripts&lt;/key&gt;&lt;value&gt;src/main/jooq/schema.sql&lt;/value&gt;&lt;/property&gt;&lt;/properties&gt;
 * &lt;/database&gt;
 * </pre>
 *
 * <p>{@code scripts} is a file, a directory of {@code .sql} files or a pattern, resolved against jOOQ's basedir (see {@link SnapshotXMLDatabase}).
 * No {@code dialect} property is needed.
 */
public class PostgresSnapshotDatabase extends SnapshotXMLDatabase
{

    @Override
    protected SnapshotReader reader()
    {
        return PostgresSnapshotDialect.READER;
    }

    @Override
    protected SQLDialect dialect()
    {
        return SQLDialect.POSTGRES;
    }

    /**
     * Without the foreign keys to tables of schemas that are in the snapshot and not in the generator's configuration. For a schema it does not know,
     * jOOQ would look for the referenced table by its name in every schema it does, and find another table.
     */
    @Override
    protected void loadForeignKeys(DefaultRelations relations)
    {
        informationSchema().getReferentialConstraints().removeIf(foreignKey -> !getInputSchemata().contains(foreignKey.getUniqueConstraintSchema()));
        super.loadForeignKeys(relations);
    }
}
