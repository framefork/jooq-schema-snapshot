package org.framefork.jooq.schema.snapshot.gradle;

import org.gradle.api.provider.Property;

/**
 * {@code jooqSchemaSnapshot { database { jdbc { } } }}: an existing database the dump comes from. With no migrations configured, the tasks only read
 * it, so a read-only user is enough. {@code verifyJooqSnapshot} is never cached and never up to date with this source: the database's state is no
 * task input.
 */
public abstract class JdbcSpec
{

    /** The JDBC URL of the database. Required. */
    public abstract Property<String> getUrl();

    /** The application user, which the migrations run as. */
    public abstract Property<String> getUsername();

    /**
     * The application user's password. Pass it from an environment variable or a Gradle property, never as a literal in the build script: a literal
     * value lands in the configuration cache.
     */
    public abstract Property<String> getPassword();

    /** The user the dumper connects as, which must see every view definition (MySQL: {@code SELECT} and {@code SHOW VIEW}). Defaults to {@link #getUsername()}. */
    public abstract Property<String> getPrivilegedUsername();

    /** The privileged user's password. Defaults to {@link #getPassword()}. */
    public abstract Property<String> getPrivilegedPassword();

    /**
     * Whether the configured migrations may run against this database. Defaults to {@code false}: with migrations configured and this off, the tasks
     * fail, because the migrations would change whatever database the URL points at.
     */
    public abstract Property<Boolean> getAllowMigrations();

}
