package org.framefork.jooq.schema.snapshot.migration;

import java.nio.file.Path;
import java.util.List;

/**
 * Where a {@link MigrationRunner} migrates.
 *
 * @param jdbcUrl the database's JDBC URL
 * @param username the application user
 * @param password the application user's password
 * @param schemas the schemas the snapshot covers
 * @param projectDirectory the directory relative paths in the runner's properties resolve against
 */
public record MigrationTarget(String jdbcUrl, String username, String password, List<String> schemas, Path projectDirectory)
{

    public MigrationTarget
    {
        schemas = List.copyOf(schemas);
    }

    /** Leaves the password out, so a logged target leaks no credential. */
    @Override
    public String toString()
    {
        return "MigrationTarget[jdbcUrl=" + jdbcUrl + ", username=" + username + ", password=***, schemas=" + schemas + ", projectDirectory=" + projectDirectory + "]";
    }

}
