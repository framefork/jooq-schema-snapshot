package org.framefork.jooq.schema.snapshot.gradle;

import org.framefork.jooq.schema.snapshot.gradle.internal.ExportWorkAction;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.specs.Specs;
import org.gradle.api.tasks.OutputFile;
import org.gradle.api.tasks.TaskAction;
import org.gradle.work.DisableCachingByDefault;

/**
 * Dumps the source database, after the configured migrations, into the snapshot file in the source tree. The file is written next to the snapshot
 * as {@code .<name>.partial} and moved over it once complete, so a failed run leaves the committed snapshot as it was. Never up to date, never cached.
 */
@DisableCachingByDefault(because = "Writes into the source tree from a database, which is no task input")
public abstract class ExportJooqSnapshot extends AbstractJooqSnapshotDatabaseTask
{

    public ExportJooqSnapshot()
    {
        getOutputs().upToDateWhen(Specs.satisfyNone());
        getOutputs().doNotCacheIf("Writes into the source tree", Specs.satisfyAll());
    }

    /** The snapshot to write. */
    @OutputFile
    public abstract RegularFileProperty getSnapshotFile();

    @TaskAction
    public void export()
    {
        workQueue().submit(ExportWorkAction.class, parameters -> {
            configure(parameters);
            parameters.getSnapshotFile().set(getSnapshotFile());
        });
    }

}
