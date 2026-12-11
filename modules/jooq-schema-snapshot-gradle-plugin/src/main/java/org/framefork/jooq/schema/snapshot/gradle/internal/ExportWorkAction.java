package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.util.function.Consumer;
import org.gradle.workers.WorkAction;

/** The work of {@code exportJooqSnapshot}, in the isolated class loader of the tooling classpath; see {@link SnapshotDatabaseWork}. */
public abstract class ExportWorkAction implements WorkAction<DatabaseParameters>
{

    @Override
    public void execute()
    {
        WorkerClassLoader.run(Task.class, DatabaseParameters.class, getParameters());
    }

    static final class Task implements Consumer<DatabaseParameters>
    {

        @Override
        public void accept(DatabaseParameters parameters)
        {
            Workers.withContextClassLoader(getClass().getClassLoader(), () -> new SnapshotDatabaseWork(parameters).export());
        }

    }

}
