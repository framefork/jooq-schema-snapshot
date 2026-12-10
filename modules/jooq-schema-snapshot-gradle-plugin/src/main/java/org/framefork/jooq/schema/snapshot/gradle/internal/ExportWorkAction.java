package org.framefork.jooq.schema.snapshot.gradle.internal;

import org.gradle.workers.WorkAction;

/** The work of {@code exportJooqSnapshot}, in the isolated class loader of the tooling classpath; see {@link SnapshotDatabaseWork}. */
public abstract class ExportWorkAction implements WorkAction<DatabaseParameters>
{

    @Override
    public void execute()
    {
        Workers.withContextClassLoader(getClass().getClassLoader(), () -> new SnapshotDatabaseWork(getParameters()).export());
    }

}
