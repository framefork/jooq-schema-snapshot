package org.framefork.jooq.schema.snapshot.gradle;

import org.gradle.api.Action;
import org.gradle.api.file.ConfigurableFileCollection;
import org.gradle.api.file.RegularFileProperty;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.MapProperty;
import org.gradle.api.provider.Property;
import org.gradle.api.tasks.Nested;

/**
 * {@code jooqSchemaSnapshot { migrations { } }}: what brings the source database to the schema to dump. Every block is optional, and a block runs only
 * when it is configured; with none, the dump is of whatever the source holds. Configured blocks run in the order Flyway, SQL scripts, custom, each as
 * the application user.
 *
 * <p>What counts as configured differs, because each block has a different required part. Flyway runs once the {@code flyway { }} block is called,
 * even empty, because its locations have a default, or once {@code locationsFromSpringConfig} is set. The SQL scripts run once there is a script, and the custom runner once its runner class is set,
 * with or without the block.
 */
public abstract class MigrationsSpec
{

    private boolean flywayConfigured;
    private boolean sqlScriptsConfigured;
    private boolean customConfigured;

    /** Flyway migrations. */
    @Nested
    public abstract FlywaySpec getFlyway();

    public void flyway(Action<? super FlywaySpec> action)
    {
        flywayConfigured = true;
        action.execute(getFlyway());
    }

    /** Plain SQL scripts, after Flyway. */
    @Nested
    public abstract SqlScriptsSpec getSqlScripts();

    public void sqlScripts(Action<? super SqlScriptsSpec> action)
    {
        sqlScriptsConfigured = true;
        action.execute(getSqlScripts());
    }

    /** A {@code org.framefork.jooq.schema.snapshot.migration.MigrationRunner} of your own, after the SQL scripts. */
    @Nested
    public abstract CustomSpec getCustom();

    public void custom(Action<? super CustomSpec> action)
    {
        customConfigured = true;
        action.execute(getCustom());
    }

    boolean flywayConfigured()
    {
        return flywayConfigured || springLocationsConfigured();
    }

    /** Whether the Flyway locations come, all or some of them, from a Spring Boot configuration file. */
    boolean springLocationsConfigured()
    {
        return getFlyway().getLocationsFromSpringConfig().isPresent();
    }

    boolean sqlScriptsConfigured()
    {
        return sqlScriptsConfigured || !getSqlScripts().getScripts().isEmpty();
    }

    boolean customConfigured()
    {
        return customConfigured || getCustom().getRunnerClass().isPresent();
    }

    /** {@code migrations { flyway { } }}. Unset properties are left to Flyway's own defaults, {@code flyway.failOnMissingLocations} aside. */
    public abstract static class FlywaySpec
    {

        /**
         * The migration directories, passed to Flyway as {@code filesystem:} locations. When neither these nor {@link #getLocationsFromSpringConfig()}
         * are given, {@code src/main/resources/db/migration} of the project; once one is given, only the given ones. A location that does not exist
         * fails the task, unless {@link #getProperties()} sets {@code flyway.failOnMissingLocations} to {@code false}.
         */
        public abstract ConfigurableFileCollection getLocations();

        /**
         * A Spring Boot configuration file ({@code .yml}, {@code .yaml} or {@code .properties}), whose {@code spring.flyway.locations} are migrated
         * together with {@link #getLocations()}. No other setting of it is read. When the file sets no locations, Spring Boot's default applies,
         * {@code classpath:db/migration}.
         *
         * <p>{@code classpath:} locations are looked up in the resource directories of {@code jooqSchemaSnapshot { sourceSet }} and in
         * {@link #getSpringResourceRoots()}.
         */
        public abstract RegularFileProperty getLocationsFromSpringConfig();

        /** More directories to look up {@code classpath:} locations of {@link #getLocationsFromSpringConfig()} in, such as another project's resources. */
        public abstract ConfigurableFileCollection getSpringResourceRoots();

        /** The schema history table, {@code flyway.table}. */
        public abstract Property<String> getTable();

        /** {@code flyway.defaultSchema}. */
        public abstract Property<String> getDefaultSchema();

        /** {@code flyway.schemas}. */
        public abstract ListProperty<String> getSchemas();

        /** {@code flyway.createSchemas}. */
        public abstract Property<Boolean> getCreateSchemas();

        /** {@code flyway.outOfOrder}. */
        public abstract Property<Boolean> getOutOfOrder();

        /** {@code flyway.validateOnMigrate}. */
        public abstract Property<Boolean> getValidateOnMigrate();

        /** {@code flyway.baselineOnMigrate}. */
        public abstract Property<Boolean> getBaselineOnMigrate();

        /** Any other {@code flyway.*} configuration key, passed to Flyway's {@code configuration(Map)}; applied last, so it wins over the properties above. */
        public abstract MapProperty<String, String> getProperties();

    }

    /** {@code migrations { sqlScripts { } }}. */
    public abstract static class SqlScriptsSpec
    {

        /**
         * The scripts: files, and directories whose {@code .sql} files directly inside count. They run ordered by file name, each as one JDBC
         * {@code execute}, so one file may hold several statements (the MySQL connection allows multiple queries).
         */
        public abstract ConfigurableFileCollection getScripts();

    }

    /** {@code migrations { custom { } }}. */
    public abstract static class CustomSpec
    {

        /**
         * The class name of a {@code org.framefork.jooq.schema.snapshot.migration.MigrationRunner} with a public no-arg constructor. Add its artifact
         * to the {@code jooqSchemaSnapshotTooling} configuration.
         */
        public abstract Property<String> getRunnerClass();

        /**
         * Passed to the runner, and inputs of the tasks as strings. A file a property names is no task input: when the runner reads files, such as
         * a changelog, a change to them does not make a cached {@code verifyJooqSnapshot} run again.
         */
        public abstract MapProperty<String, String> getProperties();

    }

}
