package org.framefork.jooq.schema.snapshot.gradle.internal;

import java.util.Map;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.framefork.jooq.schema.snapshot.migration.MigrationRunner;
import org.framefork.jooq.schema.snapshot.migration.MigrationTarget;
import org.gradle.api.logging.Logger;
import org.gradle.api.logging.Logging;

/**
 * {@code migrations { flyway { } }}: Flyway configured entirely through its {@code flyway.*} keys, so the plugin mirrors none of Flyway's API. Loaded by
 * name, only when the block is configured, because Flyway is on the worker classpath only then.
 */
public final class FlywayMigrationRunner implements MigrationRunner
{

    private static final Logger log = Logging.getLogger(FlywayMigrationRunner.class);

    @Override
    public void migrate(MigrationTarget target, Map<String, String> properties)
    {
        MigrateResult result = Flyway.configure(Thread.currentThread().getContextClassLoader())
            .dataSource(target.jdbcUrl(), target.username(), target.password())
            .configuration(properties)
            .load()
            .migrate();
        log.lifecycle("[jooq-schema-snapshot] Flyway applied {} migrations", result.migrationsExecuted);
    }

}
