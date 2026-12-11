package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.time.Duration;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.workers.WorkParameters;

/** The parameters of {@link ExportWorkAction} and {@link VerifyWorkAction}, see {@code AbstractJooqSnapshotDatabaseTask}; the verify-only ones are unset for the export. */
public interface DatabaseParameters extends WorkParameters
{

    Property<String> getTaskPath();

    Property<String> getDialect();

    Property<String> getSourceKind();

    Property<String> getImage();

    Property<Boolean> getTmpfs();

    Property<String> getDatabaseName();

    Property<String> getUsername();

    Property<String> getPassword();

    MapProperty<String, String> getEnv();

    ListProperty<String> getCommand();

    MapProperty<String, String> getLabels();

    Property<Duration> getStartupTimeout();

    Property<String> getJdbcUrl();

    Property<String> getJdbcUsername();

    Property<String> getJdbcPassword();

    Property<String> getJdbcPrivilegedUsername();

    Property<String> getJdbcPrivilegedPassword();

    Property<Boolean> getAllowMigrations();

    Property<Boolean> getFlywayEnabled();

    ConfigurableFileCollection getFlywayLocations();

    MapProperty<String, String> getFlywayProperties();

    ConfigurableFileCollection getSqlScripts();

    MapProperty<String, String> getSqlScriptsConnectionProperties();

    Property<String> getCustomRunnerClass();

    MapProperty<String, String> getCustomRunnerProperties();

    ListProperty<String> getSchemas();

    ListProperty<String> getIncludes();

    ListProperty<String> getExcludes();

    Property<String> getRoutines();

    Property<String> getViews();

    Property<String> getViewColumnHeader();

    MapProperty<String, String> getDialectOptions();

    DirectoryProperty getProjectDirectory();

    DirectoryProperty getRootDirectory();

    /** The export's target, or the verify task's committed snapshot. */
    RegularFileProperty getSnapshotFile();

    RegularFileProperty getCodegenConfiguration();

    ListProperty<String> getGeneratorSchemas();

    Property<Boolean> getGenerateViews();

    Property<String> getPackageName();

    Property<String> getJooqVersion();

    Property<String> getJooqGroup();

    Property<Boolean> getReaderDriftCheck();

    Property<String> getExportCommand();

    DirectoryProperty getReportDirectory();

}
