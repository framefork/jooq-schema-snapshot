package org.framefork.jooq.schema.snapshot.gradle;

import javax.inject.Inject;
import org.framefork.jooq.schema.snapshot.gradle.internal.GenerateFromSnapshotWorkAction;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.CacheableTask;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;
import org.gradle.workers.WorkQueue;
import org.gradle.workers.WorkerExecutor;

/**
 * Generates the jOOQ classes from the committed snapshot: jOOQ's {@code JavaGenerator} on the dialect's snapshot {@code Database}, with the consumer's
 * generator configuration and the consumer's jOOQ version. Needs no database and no Docker.
 */
@CacheableTask
public abstract class GenerateJooqFromSnapshot extends DefaultTask
{

    public GenerateJooqFromSnapshot()
    {
        getRoutines().convention(AbstractJooqSnapshotDatabaseTask.DEFAULT_DUMP_MODE);
        getGenerateViews().convention(true);
    }

    @Input
    public abstract Property<String> getDialect();

    @InputFile
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getSnapshotFile();

    @InputFile
    @Optional
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getCodegenConfiguration();

    @Input
    public abstract ListProperty<String> getSchemas();

    /** How much of the routines the snapshot holds, {@code dump { routines }}. With {@code none}, the generated code has none either. */
    @Input
    public abstract Property<String> getRoutines();

    /** Whether views get generated classes, {@code jooqSchemaSnapshot { generateViews }}. */
    @Input
    public abstract Property<Boolean> getGenerateViews();

    @Input
    public abstract Property<String> getPackageName();

    @Input
    public abstract Property<String> getJooqVersion();

    @Input
    public abstract Property<String> getJooqGroup();

    /** The worker classpath: the consumer's jOOQ code generator, the dialect artifact and {@code jooqSchemaSnapshotTooling}. */
    @Classpath
    public abstract ConfigurableFileCollection getToolingClasspath();

    /** jOOQ's basedir, which relative paths in the codegen configuration resolve against. */
    @Internal
    public abstract DirectoryProperty getBasedir();

    @OutputDirectory
    public abstract DirectoryProperty getOutputDirectory();

    // Gradle injects services into abstract getters of its managed types.
    @Inject
    @SuppressWarnings("JavaxInjectOnAbstractMethod")
    protected abstract WorkerExecutor getWorkerExecutor();

    @TaskAction
    public void generate()
    {
        WorkQueue queue = getWorkerExecutor().classLoaderIsolation(spec -> spec.getClasspath().from(getToolingClasspath()));
        queue.submit(GenerateFromSnapshotWorkAction.class, parameters -> {
            parameters.getDialect().set(getDialect());
            parameters.getSnapshotFile().set(getSnapshotFile());
            parameters.getCodegenConfiguration().set(getCodegenConfiguration());
            parameters.getSchemas().set(getSchemas());
            parameters.getRoutines().set(getRoutines());
            parameters.getGenerateViews().set(getGenerateViews());
            parameters.getPackageName().set(getPackageName());
            parameters.getJooqVersion().set(getJooqVersion());
            parameters.getJooqGroup().set(getJooqGroup());
            parameters.getBasedir().set(getBasedir());
            parameters.getOutputDirectory().set(getOutputDirectory());
        });
    }

}
