package org.framefork.jooq.schema.snapshot.migration;

import java.util.Map;

/**
 * Brings the source database to the schema to snapshot, before the dumper runs. A build tool runs it with the tooling classpath as the thread's
 * context class loader and instantiates it by class name, with its public no-arg constructor.
 */
public interface MigrationRunner
{

    /**
     * Migrates the target database.
     *
     * @param target where to migrate, as the application user
     * @param properties the runner's own settings, as the build configures them
     */
    void migrate(MigrationTarget target, Map<String, String> properties) throws Exception;

}
