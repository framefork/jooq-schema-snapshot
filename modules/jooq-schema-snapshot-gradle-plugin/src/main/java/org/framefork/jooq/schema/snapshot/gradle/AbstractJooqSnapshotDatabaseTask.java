package org.framefork.jooq.schema.snapshot.gradle;

import java.sql.DriverManager;
import java.time.Duration;
import javax.inject.Inject;
import org.framefork.jooq.schema.snapshot.gradle.internal.DatabaseParameters;
import org.gradle.api.DefaultTask;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.provider.Provider;
import org.gradle.api.tasks.Classpath;
import org.gradle.api.tasks.Input;
import org.gradle.api.tasks.InputFiles;
import org.gradle.api.tasks.Internal;
import org.gradle.api.tasks.Optional;
import org.gradle.api.tasks.PathSensitive;
import org.gradle.api.tasks.PathSensitivity;
import org.gradle.work.DisableCachingByDefault;
import org.gradle.workers.WorkQueue;
import org.gradle.workers.WorkerExecutor;

/**
 * What {@link ExportJooqSnapshot} and {@link VerifyJooqSnapshot} share: the database source, the migrations and the dump options. The plugin wires every
 * property from the {@code jooqSchemaSnapshot { }} extension.
 */
@DisableCachingByDefault(because = "Each subclass decides: the export is never cached, the verify task is cacheable with the Testcontainers source")
public abstract class AbstractJooqSnapshotDatabaseTask extends DefaultTask
{

    static final String DEFAULT_DUMP_MODE = "signatures";

    public AbstractJooqSnapshotDatabaseTask()
    {
        getRoutines().convention(DEFAULT_DUMP_MODE);
        getViews().convention(defaultViews(getViewColumnHeader()));
    }

    /** The default of {@code views}: a snapshot of view signatures needs the headers that {@code never} leaves out. */
    static Provider<String> defaultViews(Provider<String> viewColumnHeader)
    {
        return viewColumnHeader.map(mode -> "never".equalsIgnoreCase(mode) ? "full" : DEFAULT_DUMP_MODE).orElse(DEFAULT_DUMP_MODE);
    }

    @Input
    public abstract Property<String> getDialect();

    /** {@code testcontainers} or {@code jdbc}. */
    @Input
    public abstract Property<String> getSourceKind();

    // database { testcontainers { } }

    @Input
    @Optional
    public abstract Property<String> getImage();

    @Input
    public abstract Property<Boolean> getTmpfs();

    @Input
    @Optional
    public abstract Property<String> getDatabaseName();

    @Input
    @Optional
    public abstract Property<String> getUsername();

    /** The throwaway container's password: an input, since a prebuilt image's credentials are part of what the dump depends on. */
    @Input
    @Optional
    public abstract Property<String> getPassword();

    @Input
    public abstract MapProperty<String, String> getEnv();

    @Input
    public abstract ListProperty<String> getCommand();

    @Input
    public abstract MapProperty<String, String> getLabels();

    @Input
    @Optional
    public abstract Property<Duration> getStartupTimeout();

    // database { jdbc { } }

    @Input
    @Optional
    public abstract Property<String> getJdbcUrl();

    @Input
    @Optional
    public abstract Property<String> getJdbcUsername();

    /** Read only when the task runs, and no input, so a password from an environment variable is never stored with the task's state. */
    @Internal
    public abstract Property<String> getJdbcPassword();

    @Input
    @Optional
    public abstract Property<String> getJdbcPrivilegedUsername();

    @Internal
    public abstract Property<String> getJdbcPrivilegedPassword();

    @Input
    public abstract Property<Boolean> getAllowMigrations();

    // migrations { }

    @Input
    public abstract Property<Boolean> getFlywayEnabled();

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getFlywayLocations();

    /** The Flyway configuration as {@code flyway.*} keys, the locations aside. */
    @Input
    public abstract MapProperty<String, String> getFlywayProperties();

    @InputFiles
    @PathSensitive(PathSensitivity.RELATIVE)
    public abstract ConfigurableFileCollection getSqlScripts();

    /** The dialect's JDBC connection properties for the SQL scripts, such as MySQL's {@code allowMultiQueries}. */
    @Input
    public abstract MapProperty<String, String> getSqlScriptsConnectionProperties();

    @Input
    @Optional
    public abstract Property<String> getCustomRunnerClass();

    @Input
    public abstract MapProperty<String, String> getCustomRunnerProperties();

    // dump { }

    @Input
    public abstract ListProperty<String> getSchemas();

    @Input
    public abstract ListProperty<String> getIncludes();

    @Input
    public abstract ListProperty<String> getExcludes();

    @Input
    public abstract Property<String> getRoutines();

    @Input
    public abstract Property<String> getViews();

    @Input
    public abstract Property<String> getViewColumnHeader();

    @Input
    public abstract MapProperty<String, String> getDialectOptions();

    /** The worker classpath: the code generator and the dialect, plus the JDBC driver and what the configured source and migrations need. */
    @Classpath
    public abstract ConfigurableFileCollection getToolingClasspath();

    /** What relative paths in the migration runners' properties resolve against. */
    @Internal
    public abstract DirectoryProperty getProjectDirectory();

    /** What the paths in the messages are relative to. */
    @Internal
    public abstract DirectoryProperty getRootDirectory();

    // Gradle injects services into abstract getters of its managed types.
    @Inject
    @SuppressWarnings("JavaxInjectOnAbstractMethod")
    protected abstract WorkerExecutor getWorkerExecutor();

    /** Whether the configured source is an existing database by JDBC URL. */
    @Internal
    protected boolean isJdbcSource()
    {
        return DatabaseSpec.SourceKind.JDBC.name().equals(getSourceKind().get());
    }

    /** A queue that runs the work with the tooling classpath in an isolated class loader. */
    protected WorkQueue workQueue()
    {
        // The worker lists the registered JDBC drivers when it ends, and the first such call in a JVM loads those of the thread's context class loader.
        // From here these are the drivers of the build script's classpath, which other build logic can rely on, and not those of the worker.
        DriverManager.getDrivers();
        return getWorkerExecutor().classLoaderIsolation(spec -> spec.getClasspath().from(getToolingClasspath()));
    }

    /** Copies the shared properties into the work parameters. */
    protected void configure(DatabaseParameters parameters)
    {
        parameters.getTaskPath().set(getPath());
        parameters.getDialect().set(getDialect());
        parameters.getSourceKind().set(getSourceKind());
        parameters.getImage().set(getImage());
        parameters.getTmpfs().set(getTmpfs());
        parameters.getDatabaseName().set(getDatabaseName());
        parameters.getUsername().set(getUsername());
        parameters.getPassword().set(getPassword());
        parameters.getEnv().set(getEnv());
        parameters.getCommand().set(getCommand());
        parameters.getLabels().set(getLabels());
        parameters.getStartupTimeout().set(getStartupTimeout());
        parameters.getJdbcUrl().set(getJdbcUrl());
        parameters.getJdbcUsername().set(getJdbcUsername());
        parameters.getJdbcPassword().set(getJdbcPassword());
        parameters.getJdbcPrivilegedUsername().set(getJdbcPrivilegedUsername());
        parameters.getJdbcPrivilegedPassword().set(getJdbcPrivilegedPassword());
        parameters.getAllowMigrations().set(getAllowMigrations());
        parameters.getFlywayEnabled().set(getFlywayEnabled());
        parameters.getFlywayLocations().from(getFlywayLocations());
        parameters.getFlywayProperties().set(getFlywayProperties());
        parameters.getSqlScripts().from(getSqlScripts());
        parameters.getSqlScriptsConnectionProperties().set(getSqlScriptsConnectionProperties());
        parameters.getCustomRunnerClass().set(getCustomRunnerClass());
        parameters.getCustomRunnerProperties().set(getCustomRunnerProperties());
        parameters.getSchemas().set(getSchemas());
        parameters.getIncludes().set(getIncludes());
        parameters.getExcludes().set(getExcludes());
        parameters.getRoutines().set(getRoutines());
        parameters.getViews().set(getViews());
        parameters.getViewColumnHeader().set(getViewColumnHeader());
        parameters.getDialectOptions().set(getDialectOptions());
        parameters.getProjectDirectory().set(getProjectDirectory());
        parameters.getRootDirectory().set(getRootDirectory());
    }

}
