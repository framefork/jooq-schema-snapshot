package org.framefork.jooq.schema.snapshot.gradle;

import org.gradle.api.Action;
import org.gradle.api.file.DirectoryProperty;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Nested;

/**
 * The {@code jooqSchemaSnapshot { }} extension: which dialect, where the snapshot lives, how the generated code is configured, and where the dump
 * comes from. Only {@link #getDialect()} is required.
 */
public abstract class JooqSchemaSnapshotExtension
{

    /** The extension's name in the build script. */
    public static final String NAME = "jooqSchemaSnapshot";

    /** The dialect id, such as {@code "mysql"}. Selects the dialect on the worker classpath and its default tooling coordinates. Required. */
    public abstract Property<String> getDialect();

    /**
     * The dialect's artifact on the worker classpath, as {@code group:name:version}. Defaults to {@code org.framefork:jooq-schema-snapshot-<dialect>} at
     * the plugin's own version for the dialects this plugin knows; for another dialect, add its artifact to {@code jooqSchemaSnapshotTooling}.
     */
    public abstract Property<String> getDialectArtifact();

    /** The committed snapshot. Defaults to {@code src/main/jooq/schema.sql}. */
    public abstract RegularFileProperty getSnapshotFile();

    /**
     * The schemas to dump. Empty, the default, means the connection's current database or schema at dump time. Also becomes the generator's
     * {@code <schemata>} when the {@link #getCodegenConfiguration() codegen configuration} names none.
     */
    public abstract ListProperty<String> getSchemas();

    /** The package of the generated code, {@code <target><packageName>}. Defaults to {@code <project group>.jooq}. */
    public abstract Property<String> getPackageName();

    /** Where the code is generated, {@code <target><directory>}. Defaults to {@code build/generated-sources/jooq}. It is cleaned on every run. */
    public abstract DirectoryProperty getOutputDirectory();

    /** The source set that compiles the generated code, and whose {@code compileClasspath} gives the jOOQ version. Defaults to {@code main}. */
    public abstract Property<String> getSourceSet();

    /**
     * A jOOQ code generator configuration XML file ({@code <configuration>}, jOOQ's own format): forced types, naming strategy, includes and
     * excludes, the {@code <generate>} flags. The plugin sets the database, the target and the JDBC connection itself; see the README.
     */
    public abstract RegularFileProperty getCodegenConfiguration();

    /**
     * Whether the generated code has classes of the views in the snapshot. Defaults to {@code true}. What the export dumps does not depend on it: see
     * {@code dump { views }} for that.
     */
    public abstract Property<Boolean> getGenerateViews();

    /** The jOOQ version the code is generated with. Defaults to the one {@code jooq} artifact on the source set's {@code compileClasspath}. */
    public abstract Property<String> getJooqVersion();

    /** The jOOQ group, such as {@code org.jooq} or a commercial edition's group. Defaults to the group of the detected {@code jooq} artifact. */
    public abstract Property<String> getJooqGroup();

    /** Where the dump comes from: a Testcontainers database (the default) or an existing database by JDBC URL. */
    @Nested
    public abstract DatabaseSpec getDatabase();

    public void database(Action<? super DatabaseSpec> action)
    {
        action.execute(getDatabase());
    }

    /** What brings the source database to the schema to dump. Nothing by default. */
    @Nested
    public abstract MigrationsSpec getMigrations();

    public void migrations(Action<? super MigrationsSpec> action)
    {
        action.execute(getMigrations());
    }

    /** What to dump and how, for both {@code exportJooqSnapshot} and {@code verifyJooqSnapshot}. */
    @Nested
    public abstract DumpSpec getDump();

    public void dump(Action<? super DumpSpec> action)
    {
        action.execute(getDump());
    }

    /** How {@code verifyJooqSnapshot} runs and reports. */
    @Nested
    public abstract VerifySpec getVerify();

    public void verify(Action<? super VerifySpec> action)
    {
        action.execute(getVerify());
    }

}
