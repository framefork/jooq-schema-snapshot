package org.framefork.jooq.schema.snapshot.gradle;

import org.framefork.jooq.schema.snapshot.gradle.internal.VerifyWorkAction;
import org.gradle.api.Task;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.specs.Spec;
import org.gradle.api.tasks.CacheableTask;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFile;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.OutputDirectory;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.api.tasks.TaskAction;

/**
 * The drift check. Dumps the source database as {@link ExportJooqSnapshot} does, into {@link #getReportDirectory()}, and fails when the committed
 * snapshot differs from it (stale snapshot), or when the dialect's reader reads the dump differently from how jOOQ reads the live database, as a model
 * or as generated Java (reader drift). Every problem found is reported, not only the first.
 *
 * <p>Cacheable with the Testcontainers source, whose inputs (the image, the migrations, the options) decide the result. Never cached and never up to
 * date with the JDBC source, whose database state is no input.
 */
@CacheableTask
public abstract class VerifyJooqSnapshot extends AbstractJooqSnapshotDatabaseTask
{

    public VerifyJooqSnapshot()
    {
        getGenerateViews().convention(true);
        getOutputs().upToDateWhen(new NotJdbcSource());
        getOutputs().doNotCacheIf("The JDBC source's database state is no task input", new JdbcSource());
    }

    /**
     * The committed snapshot. A missing file is no error of the task's inputs: the check then reports every object as missing.
     */
    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getCommittedSnapshot();

    @InputFile
    @Optional
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract RegularFileProperty getCodegenConfiguration();

    /** The schemas of the generated code, when the codegen configuration names none; see {@code jooqSchemaSnapshot { schemas }}. */
    @Input
    public abstract ListProperty<String> getGeneratorSchemas();

    /** Whether views get generated classes, {@code jooqSchemaSnapshot { generateViews }}. */
    @Input
    public abstract Property<Boolean> getGenerateViews();

    @Input
    public abstract Property<String> getPackageName();

    @Input
    public abstract Property<String> getJooqVersion();

    @Input
    public abstract Property<String> getJooqGroup();

    @Input
    public abstract Property<Boolean> getReaderDriftCheck();

    @Input
    public abstract Property<String> getExportCommand();

    /** The expected snapshot and, after a reader drift, both sides of it under {@code reader-check/}. */
    @OutputDirectory
    public abstract DirectoryProperty getReportDirectory();

    @TaskAction
    public void verify()
    {
        workQueue().submit(VerifyWorkAction.class, parameters -> {
            configure(parameters);
            parameters.getSnapshotFile().set(getCommittedSnapshot());
            parameters.getCodegenConfiguration().set(getCodegenConfiguration());
            parameters.getGeneratorSchemas().set(getGeneratorSchemas());
            parameters.getGenerateViews().set(getGenerateViews());
            parameters.getPackageName().set(getPackageName());
            parameters.getJooqVersion().set(getJooqVersion());
            parameters.getJooqGroup().set(getJooqGroup());
            parameters.getReaderDriftCheck().set(getReaderDriftCheck());
            parameters.getExportCommand().set(getExportCommand());
            parameters.getReportDirectory().set(getReportDirectory());
        });
    }

    /** Whether the task uses the JDBC source; a named class, so the configuration cache stores it as a plain object. */
    private static final class JdbcSource implements Spec<Task>
    {

        @Override
        public boolean isSatisfiedBy(Task task)
        {
            return ((VerifyJooqSnapshot) task).isJdbcSource();
        }

    }

    /** The negation of {@link JdbcSource}. */
    private static final class NotJdbcSource implements Spec<Task>
    {

        @Override
        public boolean isSatisfiedBy(Task task)
        {
            return !((VerifyJooqSnapshot) task).isJdbcSource();
        }

    }

}
